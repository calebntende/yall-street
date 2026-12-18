# Y'all Street – AWS Deployment Readiness Audit

Audit date: 2026-12-15 · Region: us-east-1 · Account 003089284842 (shared with other teams' stacks – only `yall-street*` resources were inspected)
Method: read-only AWS CLI, HTTPS requests through CloudFront, a Node WebSocket/STOMP client, CloudWatch logs, repository inspection.
No branch was merged/pushed/rebased; no source file or AWS resource was modified. The only state change was creating **two test users** (`audit_a_1797366411`, `audit_b_1797366411`, ids 5 and 6) plus a few simulated orders on them (see §4). Secret values were never printed. Test users are not deleted (no approval); remove them at your discretion.

## 0. Executive summary

**Recommendation: NOT ready for a PR into main as-is.** Fix the items marked CRITICAL first.

| # | Finding | Severity |
|---|---|---|
| 1 | Deployed backend runs `SPRING_PROFILES_ACTIVE=dev`: loads `db/dev` seeds (V20 `admin` user; README documents the dev password) on a public internet endpoint | Critical |
| 2 | **Buying more of a stock already held returns HTTP 500** (`uq_position_user_symbol` violation; `OrderService` loads the existing position only for SELL). Reproduced on AWS; code identical on main | Critical |
| 3 | Deployed frontend and backend are **out of sync and untraceable**: the UI was built from the local working tree (uncommitted changes), the backend image is `47d14ba` (a main-line commit not in your branch). The UI calls `GET /yall/orders/client/{id}`, which the deployed backend lacks (500) | Critical |
| 4 | RDS: backups disabled (retention 0), unencrypted, single-AZ, no deletion protection | High |
| 5 | ALB is public on HTTP/80 from 0.0.0.0/0 – CloudFront can be bypassed (verified: `/actuator/health` answers directly); CloudFront→ALB is plain HTTP; no origin-secret header | High |
| 6 | Kafka + RabbitMQ in the same task as Spring, Kafka data in `/tmp` (ephemeral), plaintext, one task, `:latest` image tag | High |
| 7 | Fauxnance market-data budget exhausted (1000/1000), no live price ticks received over WS during tests | Medium |

## 1. Git branch compatibility

- Current branch `S5---Caleb`, HEAD `fa6aa8c99d208ec83c2abf1a478a1e9d419fcc17`; `origin/main` = `581a90879b849f20b186611df09742d9e8bab882` (fetched; nothing merged).
- Merge base = HEAD. Branch is **0 ahead / 9 behind** main → a merge is a **fast-forward**; **no content conflicts** with committed code.
- Missing from your branch (in main): registration page improvements (validation, DOB picker, loading state), analyst dashboard (full order activity log, order-detail pop-up, hidden trading for analysts), admin trading-activity order links, `ActivityLogRepository`/`AdminService`/`AnalystActivityLogService` query changes (+ tests). 30 files, +497/−107.
- **Migrations:** none added/changed in main (latest V30). **Dependencies** (`pom.xml`, `package*.json`), Dockerfiles, YAML/compose, Jenkinsfile: no differences. **API contracts:** no new/removed endpoints; the diff only changes existing admin/analyst repository queries and frontend services. No env-var changes.
- **Uncommitted work (important):** 13 modified + 2 untracked files in the working tree (order ticket / trade modal / `order-submission.service.ts`, `BuyController` + `OrderService` `GET /orders/client/{clientOrderId}`, tests). Main also touched `stock-details.*` which you modify locally → **expect a conflict in `stock-details.html/.ts`** when committing your work on top of main. Commit/stash first, then merge main.
- Rebuild needed after merging main: **frontend – yes** (many files); **backend – yes** (repository/service changes → new image). No DB migration needed.

## 2. AWS architecture (as found)

```
Browser ─HTTPS─> CloudFront E2TQ3JVSK9W1VB (d2qgn7v42nhsyz.cloudfront.net, default cert, PriceClass_All)
   ├─ default  → S3 yall-street-ui-… (OAC, public access blocked, bucket policy scoped to the distribution)
   │              viewer-request function `yall-street-spa-fallback` (SPA routing)
   └─ /api/*, /yall/*, /ws, /ws/* → origin yall-street-alb (HTTP only), CachingDisabled + AllViewer
ALB yall-street-alb (internet-facing, 2 AZs, SG open 0.0.0.0/0:80, single HTTP:80 listener) → TG yall-street-api :8083 (/actuator/health, 15 s, healthy)
ECS Fargate cluster yall-street, service api (desired 1, running 1), task def yall-street-api:2, 1 vCPU/3 GB, awsvpc, public IP
   containers: server (ECR yall-street-api:latest) + kafka (apache/kafka:3.8.0, KRaft) + rabbitmq:3.13-management-alpine (STOMP)
RDS PostgreSQL 16.13 yall-street-db (db.t4g.micro, 20 GB gp2, private, SG only from task SG)
Secrets Manager yall-street/api (DB_PASSWORD, JWT_SECRET, FAUXNANCE_API_KEY, WS_RELAY_PASSCODE; no rotation)
CloudWatch log group /ecs/yall-street-api (retention: never expire)
```

### Component health
| Component | Status | Notes |
|---|---|---|
| ECS service/task | Healthy | Circuit breaker **disabled**; no auto-rollback; container health check only on kafka/rabbitmq (server relies on ALB check); no task role (not needed today) |
| ECR `yall-street-api` | OK | Tags: `latest`+`47d14ba` (digest f1f5c654…, **running**), `581a908`, `fa6aa8c` (pushed later, **not deployed**). Tags mutable, no scan-on-push, no lifecycle policy |
| RDS | Reachable by app | Flyway validated 31 migrations on startup, schema `leap_247` at version 30. Backups 0, no encryption, Single-AZ, gp2 |
| S3 | OK | Private, OAC. Old `main-EJT4QBPC.js` bundle and chunks from an earlier deploy remain (harmless clutter); versioning not enabled |
| CloudFront | Works | SPA deep links `/login`, `/portfolio`, `/some/deep/route` → 200 via function. `CustomErrorResponses` empty (function does it). Missing asset → 403 XML (not a friendly 404). Security headers on API: `X-Frame-Options`, `nosniff`; no HSTS/CSP seen |
| ALB | OK, risky | HTTP only, no WAF, direct access possible |
| IAM `yall-street-ecs-exec` | Good | Managed exec policy + inline `GetSecretValue` on that single secret only. Not over-privileged |
| Security groups | Mixed | Active VPC (default `vpc-04d7…`): alb→task :8083, task→db :5432 only (good). **Orphans** in non-default VPC `vpc-0528…` (`yall-street-svc-sg`, `yall-street-alb-sg`, `yall-street-db-sg`, ports 8080/3000) – unused leftovers |
| Logs | Present | See §4/§5; no retention policy |

### Single points of failure
One task (desired=1; deploy replaces it, brief downtime), Kafka/RabbitMQ inside that task, single-AZ RDS with no backups, one-account admin path.

### Deployed-version traceability
- Backend: running image digest `sha256:f1f5c654…` = ECR tags `latest` and `47d14ba` → commit **47d14ba** (“Merge origin/main into test_branch”, in `origin/main`, **not** an ancestor of your HEAD). The task definition references the mutable `:latest`, so traceability depends on the tag-to-digest mapping above.
- Frontend: S3 `main-74A6CWSQ.js` and chunks are byte-name-identical to local `client/app/dist/leap-client/browser` built 17:20 from **the working tree**, which has uncommitted changes. **No commit corresponds exactly to the deployed UI.** No version/commit marker exists in the bundle or S3 metadata → traceability gap.
- Consequence verified: `GET /yall/orders/client/<uuid>` on AWS → 500, i.e. the new UI feature that depends on it has no backend.

## 3. End-to-end test results (via CloudFront; Playwright/browser UI automation was **not** run)

Legend: PASS = executed and observed; PARTIAL; FAIL; NOT TESTED.

| Area | Result | Evidence |
|---|---|---|
| Angular loads, deep-link refresh | PASS | `/`, `/login`, `/portfolio`, unknown route → 200 text/html |
| Rendered UI, loading/error states | NOT TESTED | No browser run; API error shape `{code,message}` seen |
| Registration | PASS | 201 ×2; invalid input → `VALIDATION_ERROR` |
| Login / logout | PASS | JWT issued (60 min); bad password 401; after logout the same token → 401 (revocation works) |
| JWT auth/authz | PASS | no token 401; garbage token 401; CLIENT→`/yall/admin/*` and `/yall/analytics/*` 403; CLIENT→other user's `/yall/users/{name}` 403 |
| Stock search | PASS | `GET /yall/search?q=app` → AAPL |
| Stock details / history | PASS | AAPL quote + 1D history (`dataSource: FAUXNANCE_SYNTHETIC`) |
| Watchlist | PARTIAL | list/add return seeded defaults; removal not exercised. Per-user isolation not distinguishable (both users had identical defaults) |
| On Your Horizon | NOT TESTED | UI feature, no API exercised |
| Market buy | PASS (first buy) | AAPL ×2 → EXECUTED @329.41 |
| Market sell | PASS | AAPL ×1 executed; oversell → 409 `INSUFFICIENT_SHARES` (order recorded REJECTED) |
| **Buy of an already-held symbol** | **FAIL** | AAPL ×1 again → 500; log: `duplicate key … uq_position_user_symbol (user_id=5, AAPL)` |
| Limit orders | PASS (placement) | MSFT limit @1.00 → 202 PENDING. Fill/cancel not tested |
| Invalid symbol | PASS | 404 `SYMBOL_NOT_FOUND`, order recorded REJECTED |
| Portfolio holdings | PASS | AAPL qty 1 avg 329.41 |
| Cash balance | PASS | 100000 − 658.82 + 329.41 = **99670.59** matches `/yall/home` (equity 329.41, total 100000 – consistent, zero P&L at same price) |
| Transaction history | PASS | `/yall/orders/history` lists executed/rejected orders |
| Historical account value | PARTIAL | `accountValueHistory` empty for a brand-new account |
| Trending / market overview | PARTIAL | `/api/market/indices` 200 (2.4 KB) but `/yall/home` carousel shows `value:null, status:"TODO"` |
| Admin dashboard | NOT TESTED | Not logged in as `admin` (would touch an existing account). Authorization boundary (403 for CLIENT) verified |
| AI insights | NOT TESTED | Python insights not deployed (`PYTHON_INTELLIGENCE_ENABLED` unset); `/user/queue/insights` exists |
| Non-numeric order id (`/yall/orders/open-limit`) | FAIL (minor) | 500 instead of 400/404 |
| Repo automated tests (`mvn test`, `ng test`, ci scripts) | NOT RUN | Not executed in this audit; `RUN_E2E_TESTS` pipeline stage has no suite |

## 4. Real-time / event-driven

| Check | Result |
|---|---|
| WSS `/ws` through CloudFront → ALB (subprotocol `v12.stomp`) | PASS |
| STOMP CONNECT without token | PASS (rejected: “Authentication required”) |
| STOMP with JWT | PASS (CONNECTED) |
| Foreign `Origin` header | PASS (403) |
| CLIENT subscribing to `/topic/admin/trades` | PASS (rejected, connection closed with ERROR) |
| Order event → user's `/user/queue/orders`, `/portfolio`, `/notifications` | PASS (1 each after MSFT buy) |
| Cross-user isolation | PASS (user B received nothing from user A's trade) |
| Admin dashboard live updates | NOT TESTED (needs admin) |
| Price ticks `/topic/prices.AAPL` | **No messages in 8 s** (market-data budget exhausted – likely cause, not proven) |
| Reconnect | PARTIAL: fresh reconnect with valid token succeeds; automatic client back-off not tested. Logs show earlier `closeCode=1006` and RabbitMQ “missed client heartbeat” closures |
| RabbitMQ | Relay connected (“System session connected”, broker available), STOMP sessions accepted/closed normally |
| Kafka | Broker healthy; producers/consumers joined groups (`leap-notifications`, `leap-alerts`, `leap-prices-*`, `yall-street-insights-consumer`, `leap-admin-trading`). **`leap-admin-trading` consumer is looping “Record in retry and not yet recovered” at `trades.executed` offset 2** (12 times in the last hour; root cause not determined – investigate before merge, main changes this area) |

**Co-location risks (Kafka + RabbitMQ + Spring in one 1 vCPU/3 GB task):** shared CPU/memory (JVM `-Xmx1g`, Kafka heap 384 MB, RabbitMQ unbounded; no per-container limits → OOM kills whole task); all brokers die with every deployment; Kafka log dir `/tmp/kafka-logs` is ephemeral (offsets/topics lost on restart; retention logs show rapid segment deletion); advertised listener `localhost`; PLAINTEXT, no auth (acceptable only because loopback); RabbitMQ management image (UI port not published); `essential=true` on all three means any broker crash restarts the API; no horizontal scaling (a second task would get its own brokers → split-brain event delivery).

## 5. Database

- Connectivity: confirmed via app (Hikari pool started, Flyway ran). Direct `psql` not attempted (RDS is private; no bastion; not creating resources).
- Flyway: 31 migrations validated; “Current version of schema leap_247: 30 … up to date”. Main and branch have identical migration sets (V1–V30; V20, V27, V2, V7 are dev-only under `db/dev`; V20/V27 are therefore applied in AWS because of the dev profile). Note the numeric gap handling relies on `db/dev` being included – **switching to the `prod` profile (no dev locations) will make Flyway see the already-applied dev versions as missing** (`validate` “applied migration not resolved locally” failure) unless `spring.flyway.ignore-migration-patterns` / `ignoreMissing` is configured, or the seed rows are cleaned deliberately. Plan this before turning dev off.
- Seeded data: demo users/profiles and `admin`; DB had 4 users before the audit. Reference data (companies, quotes) present: `/yall/stocks`, quotes and search work.
- Hibernate `ddl-auto: validate` – good. Unique constraint on positions exposes the buy bug (§3).
- Backup/recovery: **automated backups disabled (retention 0 → no PITR)**, no snapshots verified, encryption off (cannot be enabled in-place; needs snapshot-copy-restore), no deletion protection, gp2 20 GB.
- Data-loss risks on deploy: Kafka outbox/offsets are in ephemeral storage (events in flight lost on task replacement; `kafka_outbox` table in Postgres mitigates only if relay replays); single-AZ DB without backups; any bad migration cannot be rolled back.

## 6. Security findings

| Sev | Finding |
|---|---|
| Critical | `SPRING_PROFILES_ACTIVE=dev` in production task definition. Seeds the `admin` account whose password is documented in README (`README.md:206`). Public site ⇒ anyone can attempt it. (Not exercised, to avoid touching the account; treat as compromised.) Also `application-dev.yml` carries a fallback JWT key (overridden by `JWT_SECRET` env if the secret is wired as property – verify the effective value, JWT_SECRET is supplied from Secrets Manager) |
| High | ALB public on 80 from `0.0.0.0/0`; CloudFront→origin over HTTP; direct ALB access bypasses CloudFront (verified for `/actuator/health`). Fix: restrict ALB SG to the CloudFront managed prefix list `com.amazonaws.global.cloudfront.origin-facing` and require a secret `X-Origin-Verify` header (or use HTTPS origin) |
| High | RDS unencrypted, no backups |
| Medium | ECS task has a public IPv4 (SG restricts to ALB so not reachable; remove when moving to private subnets/NAT-less design is acceptable) |
| Medium | No WAF/rate limiting on `/yall/users/login` and `/register` (open public registration; no throttle observed) |
| Medium | CORS: Spring has no CORS config (same-origin through CloudFront) – OPTIONS from a foreign origin → 401, i.e. cross-origin calls are denied. WebSocket origins restricted via `WS_ALLOWED_ORIGINS` (CloudFront + `http://localhost:4200` – drop localhost in prod) |
| Medium | Secrets Manager single secret, no rotation; `JAVA_TOOL_OPTIONS`/DB user `leap_app` is also the owner/migration user (no least-privilege split) |
| Medium | CloudWatch log group never expires; error log lines contain user ids/symbols (no secrets or tokens observed in the lines reviewed) |
| Low | No HSTS/CSP headers from CloudFront; `spring.jpa.open-in-view` enabled; Docker/ECR images mutable and unscanned; `/yall/orders/<non-numeric>` → 500 |
| Good | JWT 60 min expiry, revocation persisted (V8), `JwtService` rejects secrets < 32 bytes; STOMP CONNECT/SUBSCRIBE authenticated and destination-whitelisted; `/actuator/**` (except health) requires `TRADING_OPS`; S3 private via OAC; **CloudFront does not cache API responses** (CachingDisabled; `x-cache: Miss`/`Error` on authenticated calls, `Cache-Control: no-store`); IAM execution role minimal; secrets injected by Secrets Manager, no committed credentials found in tracked files other than the documented dev password |

## 7. Jenkins / CI-CD readiness

Existing pipeline (`Jenkinsfile`, `ci/scripts/*.sh|ps1`) already provides: build frontend/backend/insights, integration tests (Postgres/Flyway/STOMP), security scans, Docker packaging, smoke test, a gated `Deploy to AWS` stage (main/`release/*` only, manual approval, credential id `yall-aws-deploy`), image tag `<sha8>-<build>`, immutable-tag check, post-deploy health poll, documented rollback (`docs/jenkins-ci-cd.md`). **It can be extended, not rewritten.**

Gaps:
1. `ci/deploy/rollout.sh` does not exist → deploy stops after pushing the image. Needed: register a new task-definition revision with the new image tag (`aws ecs describe-task-definition` → replace image → `register-task-definition` → `update-service`), `aws ecs wait services-stable`.
2. Frontend publishing: `aws s3 sync client/app/dist/leap-client/browser s3://yall-street-ui-… --delete` (index.html last, `Cache-Control: no-cache`) + `aws cloudfront create-invalidation --paths /index.html` (hashed assets don't need it).
3. Smoke test against the CloudFront URL (`smoke-test.sh` exists; point it at AWS and include register/login/buy-new-symbol/buy-existing-symbol).
4. Rollback: re-register previous task-def revision (kept; no `:latest`) and re-sync previous UI artifact (enable S3 versioning or archive the dist per build). Enable ECS deployment circuit breaker with rollback.
5. ECR: ECR tags are currently 7-char and mutable; script expects 8-char immutable `<sha>-<build>`; set `imageTagMutability=IMMUTABLE` (state change – needs approval) and stop using `:latest` in the task definition.
6. Auth: `AmazonECS`/`ECR`/`S3`/`CloudFront` least-privilege IAM user or, better, an agent instance role instead of long-lived keys; limited to the yall-street resources (account is shared with six other teams).
7. Config vars to add in Jenkins: `AWS_REGION=us-east-1`, `AWS_ECR_SERVER_REPOSITORY`, `AWS_HEALTH_URL`, plus new `AWS_UI_BUCKET`, `AWS_CF_DISTRIBUTION_ID`, `AWS_ECS_CLUSTER`, `AWS_ECS_SERVICE`.
8. `RUN_E2E_TESTS` has no suite; add a small Playwright or curl-based suite.

## 8. Infrastructure reproducibility

**Not reproducible from the repo.** The repository contains no IaC, no task definition JSON, no CloudFront/ALB/RDS definitions, no `.env` template for AWS (only `.env.example`), and `deploy-aws.sh` states it creates nothing. `docs/architecture-audit/AWS_READINESS.md` exists but is documentation only. The CloudFront SPA function code, cache/origin policies, SG rules, and secret structure live only in the console/CLI history.

Simplest approach for the remaining time: **commit an `infra/aws/` folder with (a) `task-definition.json` (parameterised image tag, no secret values), (b) `export-infra.sh` that dumps the current resource JSON (read-only), (c) `deploy.sh` = the missing `ci/deploy/rollout.sh` + UI sync + invalidation, (d) `ENVIRONMENT.md` listing variable/secret names and the manual one-time setup commands.** Defer Terraform/CDK unless time permits; it adds complexity and risk against a shared account.

## 9. Estimated monthly operating cost (us-east-1, on-demand, approximate)

| Item | ≈ USD/month |
|---|---|
| Fargate 1 vCPU / 3 GB, 24×7 | 39 |
| ALB (fixed + light LCU) | 18 |
| RDS db.t4g.micro + 20 GB gp2 | 15 |
| Public IPv4 (task + 2 ALB addresses) | 11 |
| CloudFront, S3, Secrets Manager, CloudWatch Logs, ECR | 3–6 |
| **Total** | **≈ $85–90 (~$3/day)** |

Savings: stop the service outside demo hours (needs approval); delete orphan SGs (free); add log retention and an ECR lifecycle policy.

Unnecessary/orphaned: SGs in `vpc-0528…`, old S3 bundle `main-EJT4QBPC.js` and old chunks, untagged ECR images `581a908`/`fa6aa8c` (harmless), 2 stale test users.

## 10. Recommended fixes

**Critical**
1. Fix `OrderService` so BUY loads/locks the existing position (`findByUserIdAndSymbolForUpdate` for both sides) and add a regression test (buy twice same symbol). *Needs your approval – no source changed.*
2. Turn off the `dev` profile in the task definition; provide a real production profile/Flyway config (see §5 caveat); rotate/disable `admin` seed credential (change password hash directly through an approved migration or create a distinct production admin).
3. Rebuild both artifacts from **one committed SHA** (after merging main), deploy with that SHA tag, and record it (tag + bundle version marker).

**High**
4. Enable RDS automated backups (7 days) and deletion protection; take a manual snapshot before deployment; plan encryption via snapshot copy.
5. Lock the ALB to CloudFront (prefix list + origin secret header).
6. Investigate the `leap-admin-trading` retry loop before merge; decide whether to keep Kafka/RabbitMQ in-task (acceptable for the demo with documented risk) or disable Kafka (`APP_KAFKA_ENABLED=false` is a supported mode).
7. Enable ECS deployment circuit breaker; add ALB/container health for server; pin image tag instead of `:latest`.

**Medium**
8. Add `rollout.sh`, UI publish and invalidation to Jenkins (§7). 9. Log retention (14–30 d). 10. Rate-limit/WAF on auth endpoints. 11. Remove `http://localhost:4200` from `WS_ALLOWED_ORIGINS`. 12. Check Fauxnance budget/feature fallback for live ticks; fill the market-index carousel (`TODO` values). 13. Wire a task memory/cpu limit per container. 

**Low**
14. HSTS/CSP headers; friendly 404 for missing assets; map non-numeric order ids to 400; `open-in-view=false`; ECR scan-on-push and lifecycle; delete orphan SGs/old assets/test users.

## 11. Files that would need to change (after approval)

- `server/src/main/java/com/neueda/leap/service/OrderService.java` (+ `OrderServiceTest.java`) – buy-existing-position fix
- `server/src/main/resources/application.yml` / new `application-prod.yml` – Flyway locations, `ignore-migration-patterns`
- `Jenkinsfile`, `ci/scripts/deploy-aws.sh`, new `ci/deploy/rollout.sh`, `ci/scripts/smoke-test.sh`, `docs/jenkins-ci-cd.md`
- New `infra/aws/*` (task definition template, deploy/rollback scripts, ENVIRONMENT.md); `README.md` (remove/relocate the documented admin password, add AWS section)
- Client: commit the pending order-ticket/trade-modal work; resolve `stock-details.*` with main

## 12. Pre-merge checklist

- [ ] Commit or stash the 15 uncommitted files; run `ng test` and `mvn test` (not run in this audit)
- [ ] Merge `origin/main` locally into the branch (fast-forward + your commits); resolve `stock-details.*`
- [ ] Apply the OrderService buy fix + test; verify buy-twice on a local stack
- [ ] Confirm no new Flyway migrations conflict (none today)
- [ ] Decide production profile / dev seed handling; take RDS snapshot
- [ ] Rebuild frontend + backend from the same SHA; tag the image with that SHA
- [ ] Investigate the Kafka consumer retry loop
- [ ] Re-run this E2E checklist (add admin dashboard, insights, On Your Horizon, UI via Playwright)

## 13. Post-merge deployment plan

1. Manual RDS snapshot. 2. Jenkins build of `main` → image `<sha8>-<build>` pushed to ECR. 3. Register task-def revision 3 (new image tag, no `dev` profile), keep revision 2 for rollback. 4. `update-service` with circuit breaker; wait stable (~2–3 min, brief outage, single task). 5. Sync UI to S3, invalidate `/index.html`. 6. Smoke tests through CloudFront (register, login, buy/sell/buy-again, WS, admin). 7. Watch `/ecs/yall-street-api` for Flyway/Kafka errors for 15 min.

## 14. Rollback plan

- Backend: `aws ecs update-service --task-definition yall-street-api:2` (currently-running revision; image digest f1f5c654… also tagged `47d14ba`).
- Frontend: re-sync previous dist (enable S3 versioning first, or keep per-build artifacts in Jenkins); invalidate `/index.html`.
- Database: no migrations are expected; if one is added, restore from the pre-deploy snapshot (requires the snapshot step above – without it there is no rollback path today).

## 15. Final recommendation

**Do not open the PR/deploy as-is.** The merge itself is clean (fast-forward, no migration/dependency/config drift), but the deployed environment is not traceable to a commit, runs the dev profile with a documented admin credential, and has a reproducible HTTP 500 on repeat purchases of a held stock. After the Critical items are done and E2E is re-run, the branch is suitable for a PR into main; High items should be scheduled before any demo with real users.

### Not tested / limitations
Browser UI (Playwright) not run; admin dashboard, insights, On Your Horizon, limit-order fill, price-tick flow, automatic WS reconnect, and direct SQL checks were not validated; automated unit/integration suites were not executed; Kafka consumer retry cause is undetermined.
