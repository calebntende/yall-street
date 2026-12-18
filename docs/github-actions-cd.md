# GitHub Actions CI/CD

GitHub Actions is the sole AWS deployment authority in this repository. Jenkins and `ci/` remain a separate, optional CI pipeline; enabling its AWS stage as a second deployer would introduce competing releases and is not recommended.

| Workflow | Trigger | What it does |
|---|---|---|
| [`ci.yml`](../.github/workflows/ci.yml) | PR to `main` (opened, updated, reopened, ready for review) and `workflow_call` | Angular unit tests + production build; Spring Boot unit tests + jar; embedded-Kafka integration tests (`*PipelineTest`). No secrets, no AWS, no deployment. Status check `CI passed` aggregates all jobs. |
| [`deploy.yml`](../.github/workflows/deploy.yml) | push to `main` (incl. merged PRs), manual `workflow_dispatch` (main only) | Guard (is this commit still the tip of `main`?) → `ci.yml` on the same commit → build jar + UI from that SHA → [`scripts/aws-release.sh`](../scripts/aws-release.sh): deploy, verify, auto-rollback. |

## Deployment lifecycle (every merge to `main`)

`deploy.yml` runs fully automatically; no CloudShell step is needed for routine releases or backward-compatible migrations.

1. **Guard** – only the tip of `main` is released; stale runs skip themselves.
2. **Validate** – `ci.yml` on the same commit (frontend, backend, integration tests, *Deployment safeguards*).
3. **Migration gate** (`migration-gate` job, read-only against AWS, throwaway PostgreSQL):
   - [`scripts/release/plan.sh`](../scripts/release/plan.sh) reads the live ECS image SHA (the *deployed* backend), its `SPRING_PROFILES_ACTIVE` and the failsafe, and refuses an older/unrelated commit.
   - [`scripts/release/migration-lint.mjs`](../scripts/release/migration-lint.mjs) detects migrations added since the deployed SHA and blocks unsafe ones with actionable messages **before anything in production changes** (see *Safe migrations*).
   - [`scripts/verify-migration-compat.sh`](../scripts/verify-migration-compat.sh) (only when migrations changed): applies the deployed SHA's migrations to an empty PostgreSQL 16 (the "currently deployed schema"; `db/dev` is included when production runs the `dev` profile), applies the candidate's migrations with Flyway validation, then boots the **deployed, failsafe and candidate** jars against it with `ddl-auto=validate` and Flyway validation on, requiring `/actuator/health` UP and a database-backed request.
4. **Release** (`release` job, environment `production`, concurrency group `deploy-production`, never cancelled):
   1. Re-plan under the lock and require the same deployed/failsafe pair the gate verified (otherwise: "Production changed while this run waited… re-run").
   2. Build jar and UI; build/push `yall-street-api:<sha>` to ECR ([`push-image.sh`](../scripts/release/push-image.sh)).
   3. *Only if migrations changed:* [`rds-snapshot.sh`](../scripts/release/rds-snapshot.sh) creates a manual snapshot `predeploy-<sha12>-<timestamp>` (tagged with the release), waits for it and verifies it (`available`, manual, 100%, right instance). Snapshots are never deleted by the pipeline.
   4. *Only if migrations changed:* [`run-migration-task.sh`](../scripts/release/run-migration-task.sh) runs `com.neueda.leap.migration.FlywayMigrationMain migrate` from the **candidate image** as a one-off ECS task using the service's network and the live task definition's secrets (family `<family>-migrate`). It refuses to start if another migration task is running, Flyway holds its own database lock, and the job holds the deployment lock. Flyway validation stays on and the runner has no clean/repair/baseline. DDL is transactional, so a failed migration leaves the schema and the still-running backend untouched.
   5. [`aws-release.sh`](../scripts/aws-release.sh): archive the live UI, register a task definition, update ECS (circuit breaker), wait for the ALB target, publish S3 (hashed assets first, `index.html`/`version.json` last), **invalidate CloudFront `/*`**, then run the smoke test (health, integration flows, frontend/backend SHA equality).
   6. **Promote** the verified release to be the new failsafe (see above).
5. Previous artifacts are preserved: SHA-tagged ECR images, `_releases/<sha>/` UI archives, previous task-definition revisions, failsafe pointer history and the RDS snapshots.

### Safe migrations (expand and contract)

Backend N runs while the schema is already at N+1, and the failsafe must keep working after the migration. So a release may only **expand** the schema:

| Allowed in one release | Blocked (and the fix) |
|---|---|
| `CREATE TABLE`, `ADD COLUMN` (nullable or with `DEFAULT`), `CREATE INDEX`, backfills with `WHERE` | `DROP TABLE/COLUMN` → stop using it first, drop in a later release |
| New constraints (warned; the gate exercises the old backends against them) | `RENAME`, `ALTER COLUMN TYPE` → add new column, dual-write, backfill, switch reads, contract later |
| | `SET NOT NULL`, `ADD COLUMN … NOT NULL` without `DEFAULT` → add nullable, backfill, tighten later |
| | `TRUNCATE`, `DELETE` without `WHERE`; edited/deleted/renamed/duplicate/out-of-order migrations |

Breaking change recipe: release 1 adds the new shape and writes both; release 2 reads the new shape; once release 2 is the promoted failsafe, release 3 may contract with `-- flyway-contract: <40-char sha of release 2>` at the top of the migration. The gate accepts the marker only if that SHA is an ancestor of (or equal to) the failsafe, i.e. the rollback target no longer needs the object. The marker waives drops and `SET NOT NULL` only. A table that a migration itself rebuilds may be deleted/truncated with `-- flyway-allow: delete-without-where <reason>` (reviewable in the PR). Blocked migrations fail the *Migration gate* job with `::error` annotations; production is not modified.

### Failure handling and database recovery

| Failure point | State | What happens |
|---|---|---|
| Gate/lint/compat | Nothing changed | Fix the migration in a new commit. |
| Snapshot | Nothing changed | Run aborts. |
| Migration task | Transaction rolled back; old backend still serving | Fix forward with a new migration version. |
| Deploy/smoke failure, migrations **not** applied | Service/UI | Automatic restore of the failsafe backend and UI. |
| Deploy/smoke failure, migrations applied | Schema ahead | The failsafe was booted against the migrated schema by the gate, so the automatic restore is allowed. If a run ever lacks that verification the script refuses to roll back blindly and prints the recovery options. |
| Data corruption or an incompatible schema change slipped through | | Restore snapshot `predeploy-<sha12>-…` to a new instance (`aws rds restore-db-instance-from-db-snapshot`), then repoint the service secret/endpoint; this is the only step that is manual, and it is for disasters only. |

### Required additions to the deploy role (one-time)

Reusing the existing OIDC role, add: `rds:DescribeDBInstances`, `rds:CreateDBSnapshot`, `rds:AddTagsToResource`, `rds:DescribeDBSnapshots` on the database and `snapshot:predeploy-*`; `ecs:RunTask` (condition `ecs:cluster`), `ecs:ListTasks`, `ecs:DescribeTasks`; `iam:PassRole` for the task and execution roles (already present for the exec role); `logs:GetLogEvents` on `/ecs/yall-street-api`; `ecs:RegisterTaskDefinition` for the `-migrate` family (already `*`); `s3:PutObject` on `_releases/failsafe*`. Optional variable `RDS_INSTANCE_ID` (default `yall-street-db`). The `production` environment must be allowed to start `migration-gate` and `release` (both use OIDC subject `…:environment:production`); if you add required reviewers, expect two approvals per release.

### Tests

`node --test scripts/release/migration-lint.test.mjs scripts/release/deploy-safeguards.test.mjs` (migration lint, change detection on a temporary git repo, and static safeguards: lifecycle order, serialization, validation never disabled, no snapshot deletion, no blind rollback) and `bash scripts/aws-release-failsafe.test.sh` run in `ci.yml` (*Deployment safeguards*, which fails if a required file is missing or untracked, if an unlisted `*.test.mjs` appears, or if no test passes) and therefore on every PR and before every deployment.

## Release flow (`scripts/aws-release.sh`)

1. Checks the AWS account, immutable-tag ECR repo, ECS service, S3 bucket and CloudFront distribution exist (nothing is created).
2. Reads what is live (ECS task-definition revision/image tag, `/version.json`). Refuses if the live release is not an ancestor of this commit (stale-release protection), or if the release changes database migrations relative to the failsafe without a passed migration gate for this commit (`MIGRATION_GATE_SHA`).
3. Builds/pushes image `yall-street-api:<full commit SHA>` (an existing tag is reused, never overwritten by the release script; mutable ECR tag mode is warned about but does not block deployment). Registers a new task-definition revision copied from the live one (so Kafka/RabbitMQ feature flags, DB settings, secrets, rate-limit env stay untouched) with only the `server` image and `APP_VERSION`, `GIT_SHA`, `RELEASE_ID`, and `RELEASE_DEPLOYED_AT` changed. Updates the ECS service with the deployment circuit breaker enabled, waits for stability, confirms every running task uses the new revision and the ALB target is healthy.
4. Archives the live UI to `s3://<bucket>/_releases/<prevSHA>/`, stores the new build in `_releases/<SHA>/`, publishes the UI (hashed JS/CSS first, `index.html` and `version.json` last), invalidates CloudFront `/*`.
5. Runs [`scripts/smoke-test-aws.mjs`](../scripts/smoke-test-aws.mjs) (read-only): index.html + immutable bundle + deep link, matching frontend/backend release SHA, ID and deployment timestamp, dashboard, stock detail, search, watchlist, public DB-backed `/yall/hello/<smoke user>`, login/JWT, authenticated DB read, STOMP rejects unauthenticated CONNECT, authenticated STOMP connects, ≥2 live `/topic/prices.AAPL` ticks while the market is open (reported by `/yall/market-data/status`; fails if the provider rejects auth or the API budget is exhausted). When the market is closed the tick check is reported as `SKIP` after STOMP CONNECT and a receipted SUBSCRIBE succeed. If the status cannot be read, ticks are required. Then logout.
6. On a failure after AWS mutation begins, ECS and the frontend are restored to the pinned failsafe release `6f2ac30a515381ee02ff1a43d3164ca26bc45c54`, then CloudFront is invalidated and the restored frontend version is checked. The matching ECS task-definition revision and S3 archive must exist before a deployment is allowed to start. The pin lives in [`scripts/failsafe-release.json`](../scripts/failsafe-release.json) (`sha` + `taskDefinition`); successful later deployments do not change it. It moves only through the *Promote failsafe* workflow below. The deploy script blocks releases that add/change database migrations relative to the pin. **The database is never modified, reset or deleted**; Flyway migrations are forward-only and are not reverted.

### Database migration handoff

A release that changes the migration set is no longer blocked: it must pass the **migration gate** for that exact commit (see *Deployment lifecycle*), after which `aws-release.sh` accepts it. Never edit or remove a Flyway migration that may already be applied; add a new version instead (the gate rejects edits, deletions, renames, duplicate and out-of-order versions).

`/version.json` contains `sha`, `branch`, `releaseId`, `deployedAt` and `builtAt`. Authenticated `GET /yall/version` returns the backend `sha`, `releaseId` and `deployedAt`; the smoke test verifies they match and that the endpoint is not public. It also scans the deployed JS bundles for the order-type card text so a stale UI fails the release.

Troubleshooting: if *Configure AWS credentials (OIDC)* fails with AccessDenied, compare the role trust policy `sub` with the token subject in CloudTrail (`AssumeRoleWithWebIdentity`); organisations using immutable-ID subjects emit `repo:<org>@<orgId>/<repo>@<repoId>:environment:production`, which the trust policy must list too.

Versioning: image tag, task definition env `APP_VERSION`/`GIT_SHA`/`RELEASE_ID`, OCI label, `/version.json` and authenticated `/yall/version` all carry the commit SHA. One deployment timestamp is passed to the frontend and backend task definition.
Concurrency: `deploy-production` group, never cancels a running deployment; a newer queued run replaces an older queued one; stale runs skip themselves. To roll back deliberately, **revert on `main`** (older commits are refused). Automatic deployment-failure recovery remains pinned to the failsafe SHA above, even after newer releases succeed.
## Promoting a new failsafe

Promotion is automatic: after a release passes the health checks, smoke tests and frontend/backend SHA verification, the last `deploy.yml` step runs [`scripts/promote-failsafe.sh`](../scripts/promote-failsafe.sh) with `PROMOTE_TARGET=s3`. It re-verifies the live ECS task definition, ECR image, S3 archive and SHA, then writes `s3://<UI_BUCKET>/_releases/failsafe.json` (and an immutable copy under `_releases/failsafe-history/`). No push to `main` is needed. `aws-release.sh` and the gate read the effective failsafe with `resolve_failsafe`: the pointer in S3 or [`scripts/failsafe-release.json`](../scripts/failsafe-release.json), whichever is the descendant. The JSON file is the bootstrap/break-glass pin.

Break-glass: [`promote-failsafe.yml`](../.github/workflows/promote-failsafe.yml) (*Actions → Promote failsafe*) still opens a reviewed PR that changes `scripts/failsafe-release.json`.

## Preparing a replacement failsafe (break-glass)

No longer part of routine releases. [`prepare-failsafe-release.yml`](../.github/workflows/prepare-failsafe-release.yml) only builds a rollback candidate (image, S3 archive, task definition) without touching the service or database.

## Caching

CloudFront's default behaviour uses the managed `CachingOptimized` policy, which honours origin `Cache-Control`. Objects are uploaded with: `*.js`/`*.css` (content-hashed) `public,max-age=31536000,immutable`; `index.html` and other files `no-cache`; `version.json` `no-store`. Old hashed bundles are intentionally kept in the bucket so open tabs never get a missing/incompatible chunk. A `/*` invalidation runs on every release (the SPA fallback function caches deep links under their own URLs). No CloudFront change is required.

## One-time manual setup (needs AWS/GitHub admin)

1. **OIDC provider** (the account has none): IAM → Identity providers → add `https://token.actions.githubusercontent.com`, audience `sts.amazonaws.com` (free).
2. **IAM role** `yall-street-github-deploy` with trust policy (replace nothing else):
   ```json
   {"Version":"2012-10-17","Statement":[{"Effect":"Allow",
     "Principal":{"Federated":"arn:aws:iam::003089284842:oidc-provider/token.actions.githubusercontent.com"},
     "Action":"sts:AssumeRoleWithWebIdentity",
     "Condition":{"StringEquals":{"token.actions.githubusercontent.com:aud":"sts.amazonaws.com",
       "token.actions.githubusercontent.com:sub":"repo:neueda-kestrel/Team-9---Leap-Run-3:environment:production"}}}]}
   ```
3. **ECR repository** `yall-street-api`: *Image tag mutability* can remain as-is; the release script tags each image with the full Git commit SHA and does not overwrite an existing tag. Setting it to `IMMUTABLE` is recommended defense-in-depth, but is not required for automated deployments. The recorded audit found mutable tags.
4. **Role permissions** (least privilege, `us-east-1`, account `003089284842`):
   - `ecr:GetAuthorizationToken` on `*`; `ecr:DescribeRepositories`, `DescribeImages`, `BatchGetImage`, `GetDownloadUrlForLayer`, `BatchCheckLayerAvailability`, `InitiateLayerUpload`, `UploadLayerPart`, `CompleteLayerUpload`, `PutImage` on `repository/yall-street-api`
   - `ecs:DescribeServices`, `UpdateService` on `service/yall-street/api`; `ecs:DescribeTaskDefinition`, `RegisterTaskDefinition` on `*`; `ecs:ListTasks`, `DescribeTasks` on the cluster/tasks
   - `iam:PassRole` on `arn:aws:iam::003089284842:role/yall-street-ecs-exec` (condition `iam:PassedToService = ecs-tasks.amazonaws.com`)
   - `elasticloadbalancing:DescribeTargetHealth` on `*`
   - `s3:ListBucket`, `GetBucketLocation` on `yall-street-ui-003089284842`; `s3:GetObject`, `PutObject` on `yall-street-ui-003089284842/*` (no delete needed)
   - `cloudfront:GetDistribution`, `CreateInvalidation`, `GetInvalidation` on distribution `E2TQ3JVSK9W1VB`
   - `logs:FilterLogEvents`, `GetLogEvents`, `DescribeLogStreams` on `/ecs/yall-street-api` (diagnostics only)
   - `sts:GetCallerIdentity` needs no permission.
5. **GitHub environment** `production` (Settings → Environments): restrict *Deployment branches* to `main`; optionally add required reviewers (this makes every release wait for approval, so leave empty for fully automatic deploys). Add:
   - Variable `AWS_DEPLOY_ROLE_ARN` = the role ARN (required)
   - Secrets `SMOKE_USERNAME`, `SMOKE_PASSWORD`: an **existing, dedicated low-privilege CLIENT user** in the production database (the smoke test never registers users or trades). Required – the workflow stops before deploying if missing.
   - Optional variables overriding defaults: `AWS_REGION`, `AWS_ACCOUNT_ID`, `ECR_REPO`, `ECS_CLUSTER`, `ECS_SERVICE`, `UI_BUCKET`, `CF_DISTRIBUTION_ID`, `SITE_URL`.
6. **Branch protection / ruleset on `main`**: require pull requests and the `CI passed` status check. Repository/organisation Actions must be enabled, and allowed to use `actions/*` and `aws-actions/*`; "Workflow permissions" may stay read-only.

## Verify AWS setup without deploying

[`verify-aws.yml`](../.github/workflows/verify-aws.yml) (*Verify AWS*) is manual-only and read-only: it checks that `AWS_DEPLOY_ROLE_ARN`, `SMOKE_USERNAME` and `SMOKE_PASSWORD` are set (values never shown), assumes the role via OIDC, runs `aws sts get-caller-identity`, probes ECR/ECS/ELB/S3/CloudFront/Logs read access, and runs the smoke test. Results are listed in the run summary. It must exist on `main` to appear under Actions → *Verify AWS* → *Run workflow*, and it must be run on `main` because the `production` environment only allows that branch.

## Smoke test phases

`scripts/smoke-test-aws.mjs` has two phases, selected by `SMOKE_PHASE`:

- `preflight` (optional, e.g. before a first release; no longer used by *Verify AWS*): reachability, DB lookup, login/JWT, protected endpoints, STOMP rejects unauthenticated CONNECT. Checks that assert the identity or behaviour of a release (CloudFront `Cache-Control`, `/version.json`, UI order-type text, `/yall/version`, price ticks) still run but are printed as `SKIP ... informational`, so a stale deployment never blocks the deployment that fixes it.
- `release` (default; used by `aws-release.sh` after deploying): all checks are fatal and trigger the automatic rollback.

Price ticks: the server only publishes a tick when the price changes. With the market open the test requires 2 ticks in 60 s. It tolerates fewer **only** if the subscription was receipted, the socket stayed open, server heartbeats arrived and the REST quote was identical at start and end; otherwise it fails with connection, heartbeat and price diagnostics. Market closed: CONNECT + receipted SUBSCRIBE only.

## Verifying a release

- Actions → *Deploy* run is green and its summary shows the SHA.
- `curl -s https://d2qgn7v42nhsyz.cloudfront.net/version.json` returns the merged commit SHA.
- After logging in, `GET https://d2qgn7v42nhsyz.cloudfront.net/yall/version` returns the same `sha`, `releaseId` and `deployedAt`.
- `aws ecs describe-services --cluster yall-street --services api --query 'services[0].taskDefinition'` then `describe-task-definition` shows image `yall-street-api:<SHA>` and `APP_VERSION=<SHA>`.
- Log in on the site; prices tick and flash red/green; place a test order.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `Not authorized to perform sts:AssumeRoleWithWebIdentity` | OIDC provider missing, or trust `sub` does not equal `repo:<org>/<repo>:environment:production`; job must use `environment: production`. |
| "Missing configuration in the 'production' environment" | Add `AWS_DEPLOY_ROLE_ARN` variable / `SMOKE_*` secrets. |
| Run skipped as superseded | A newer commit is on `main`; it deploys instead. |
| "Live release … is not an ancestor" | Re-running an old commit. Revert on `main` instead. |
| ECS did not stabilise / circuit breaker rolled back | Read the tailed `/ecs/yall-street-api` logs in the job output (Flyway, DB, secrets, Kafka). The workflow has already restored the previous revision. |
| Smoke: frontend/backend release differs | ECS and S3 are not running the same release; inspect deployment logs and the ECS task definition. The job restores the previous frontend/backend where possible. |
| Smoke: price ticks missing | Market is open but no ticks: market-data budget exhausted or Kafka/RabbitMQ problem in the task; check logs. (When the market is closed the check is skipped.) Raise `SMOKE_PRICE_TIMEOUT_MS` if slow. |
| Smoke: hello/login fails | The smoke user does not exist or its password changed. |
| Users see old UI | Check `index.html` `Cache-Control` (`no-cache`) and that the invalidation completed. |
| `AccessDenied` for `s3:DeleteObject` during frontend recovery | The production deploy role is missing `s3:DeleteObject` on the UI bucket objects. Recovery must remove files absent from the archived release (including a stale `version.json`); without it, an attempted restore can leave mixed frontend assets. Add the permission before retrying the latest validated `main` release. |
| Rollback reported errors | Inspect ECS service and `s3://<bucket>/_releases/` manually; previous task definition ARN is printed at the start of the release log. |

Manual break-glass release from a laptop: `SMOKE_USERNAME=… SMOKE_PASSWORD=… bash scripts/deploy-aws-backend.sh`.

## Deployment authority and manual configuration

PR and merged-`main` triggers are GitHub Actions event subscriptions; no Jenkins webhook is required for this configured path. Set the `production` GitHub environment and IAM OIDC trust/permissions as above, and require `CI passed` in the `main` branch ruleset. These GitHub settings cannot be enforced by repository files alone. Jenkins AWS deploy remains opt-in/manual in the Jenkinsfile and its current rollout hook is not an alternative to this workflow.

The AWS task definition, CloudFront distribution, ALB, RDS, secrets, and IAM are not managed as code here. The repository deployment script only creates task-definition revisions, updates the existing ECS service, publishes S3 objects, and invalidates CloudFront; it does not provision infrastructure or change database contents. The recorded AWS audit found the service using the `dev` Spring profile and reported Flyway history containing dev-only migrations. Confirm a safe production-profile/Flyway transition and resolve the existing seeded admin account separately before changing that live task configuration; this release pipeline deliberately preserves it.

The `FAUXNANCE_DAILY_CAP` default in code is 1000; AWS should explicitly set it to 1900 as documented in the root README. API usage is reserved atomically in PostgreSQL by date, shared across backend instances, and is not reset when a task is replaced. Confirm the live task's environment and quota table before increasing or resetting the limit.

## Visual comparison (local build vs deployed site)

`node scripts/visual-compare.mjs` serves the local production build with API calls proxied to `SITE_URL` (identical data on both sides), stubs WebSocket, freezes animations, and compares full-page screenshots for desktop/mobile × light/dark. It writes `visual-report/report.html` + `report.json`, never writes baselines, and exits non-zero above `VISUAL_THRESHOLD` (default 0.2% differing pixels). Setup: `cd client/app && npm i --no-save playwright && npx playwright install chromium`. Set `VISUAL_USERNAME`/`VISUAL_PASSWORD` (a dedicated test account) to include authenticated pages such as `/orders`.
