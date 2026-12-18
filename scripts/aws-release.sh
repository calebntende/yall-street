#!/usr/bin/env bash
# Releases one git commit to the existing AWS stack, verifies it and rolls back automatically on failure.
#   backend : docker image <ECR_REPO>:<sha> -> new ECS task-definition revision -> ECS service (circuit breaker on)
#   frontend: client/app/dist/leap-client/browser -> S3 bucket (+ version.json) -> CloudFront invalidation
# Expects the jar (server/target/team-skeleton.jar) and the Angular production build to exist already, and AWS
# credentials in the environment (GitHub OIDC in CI). It creates no infrastructure and never touches the database; schema
# changes are applied beforehand by scripts/release/run-migration-task.sh (see docs/github-actions-cd.md).
# Env (all optional except RELEASE_SHA/SMOKE_*): RELEASE_SHA AWS_REGION AWS_ACCOUNT_ID ECR_REPO ECS_CLUSTER
#   ECS_SERVICE UI_BUCKET CF_DISTRIBUTION_ID SITE_URL SMOKE_USERNAME SMOKE_PASSWORD
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
source "$ROOT_DIR/scripts/aws-release-failsafe.sh"

RELEASE_SHA="${RELEASE_SHA:-$(git rev-parse HEAD)}"
RELEASE_ID="$RELEASE_SHA"
RELEASE_DEPLOYED_AT="${RELEASE_DEPLOYED_AT:-$(date -u +%FT%TZ)}"
AWS_REGION="${AWS_REGION:-us-east-1}"
AWS_ACCOUNT_ID="${AWS_ACCOUNT_ID:-003089284842}"
ECR_REPO="${ECR_REPO:-yall-street-api}"
ECS_CLUSTER="${ECS_CLUSTER:-yall-street}"
ECS_SERVICE="${ECS_SERVICE:-api}"
UI_BUCKET="${UI_BUCKET:-yall-street-ui-003089284842}"
CF_DISTRIBUTION_ID="${CF_DISTRIBUTION_ID:-E2TQ3JVSK9W1VB}"
SITE_URL="${SITE_URL:-https://d2qgn7v42nhsyz.cloudfront.net}"
DIST_DIR="${DIST_DIR:-client/app/dist/leap-client/browser}"
JAR="server/target/team-skeleton.jar"
REGISTRY="${AWS_ACCOUNT_ID}.dkr.ecr.${AWS_REGION}.amazonaws.com"
FAILSAFE_FILE="$ROOT_DIR/scripts/failsafe-release.json"
# Set by deploy.yml: the migration gate passed for this exact SHA / production migrations were applied for it / the failsafe
# backend was exercised against the migrated schema.
MIGRATION_GATE_SHA="${MIGRATION_GATE_SHA:-}"
MIGRATIONS_APPLIED="${MIGRATIONS_APPLIED:-false}"
ROLLBACK_SCHEMA_VERIFIED="${ROLLBACK_SCHEMA_VERIFIED:-false}"
IMMUTABLE="public,max-age=31536000,immutable"
REVALIDATE="no-cache"
export AWS_REGION AWS_DEFAULT_REGION="$AWS_REGION"

log() { echo "[release] $*"; }
die() { echo "[release] ERROR: $*" >&2; exit 1; }

[[ "$RELEASE_SHA" =~ ^[0-9a-f]{40}$ ]] || die "RELEASE_SHA must be a full 40-character commit SHA."
for tool in aws jq curl node git; do command -v "$tool" >/dev/null || die "$tool is required."; done
[[ -s "$JAR" ]] || die "$JAR not found; build the backend first."
[[ -s "$DIST_DIR/index.html" ]] || die "$DIST_DIR/index.html not found; build the frontend first."
[[ -n "${SMOKE_USERNAME:-}" && -n "${SMOKE_PASSWORD:-}" ]] || die "SMOKE_USERNAME and SMOKE_PASSWORD are required for the post-deployment smoke test."
[[ "$(git rev-parse HEAD)" == "$RELEASE_SHA" ]] || die "Checked-out commit does not match RELEASE_SHA."

caller_account="$(aws sts get-caller-identity --query Account --output text)" || die "AWS credentials are not configured."
[[ "$caller_account" == "$AWS_ACCOUNT_ID" ]] || die "Credentials are for account $caller_account, expected $AWS_ACCOUNT_ID."

# ---- Discover the currently released state (used for the stale check and for rollback) -------------------------
aws ecr describe-repositories --repository-names "$ECR_REPO" >/dev/null || die "ECR repository $ECR_REPO not found."
tag_mutability="$(aws ecr describe-repositories --repository-names "$ECR_REPO" \
  --query 'repositories[0].imageTagMutability' --output text)"
if [[ "$tag_mutability" != "IMMUTABLE" ]]; then
  log "WARNING: ECR repository $ECR_REPO uses $tag_mutability tags. This release uses the full commit SHA and will not overwrite an existing SHA-tagged image; IMMUTABLE tags are recommended as additional protection."
fi
# docker push finishes with a manifest HEAD that needs ecr:BatchGetImage; fail before building if the role lacks it.
if ! ecr_probe="$(aws ecr batch-get-image --repository-name "$ECR_REPO" --image-ids imageTag=permission-probe 2>&1)"; then
  die "The deploy role cannot read ECR images (add ecr:BatchGetImage and ecr:GetDownloadUrlForLayer on repository/$ECR_REPO): $ecr_probe"
fi
aws s3api head-bucket --bucket "$UI_BUCKET" || die "S3 bucket $UI_BUCKET not found."
aws cloudfront get-distribution --id "$CF_DISTRIBUTION_ID" >/dev/null || die "CloudFront distribution $CF_DISTRIBUTION_ID not found."

PREV_TD_ARN="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE" \
  --query 'services[0].taskDefinition' --output text)"
[[ "$PREV_TD_ARN" == arn:* ]] || die "ECS service $ECS_CLUSTER/$ECS_SERVICE not found."
PREV_IMAGE="$(aws ecs describe-task-definition --task-definition "$PREV_TD_ARN" \
  --query "taskDefinition.containerDefinitions[?name=='server'].image | [0]" --output text)"
PREV_BACKEND_SHA="${PREV_IMAGE##*:}"

PREV_FRONTEND_SHA="$(curl -fsS --max-time 15 -H 'Cache-Control: no-cache' "$SITE_URL/version.json?_=$RANDOM" 2>/dev/null | jq -r '.sha // empty' 2>/dev/null || true)"
log "Releasing $RELEASE_SHA. Currently live: backend ${PREV_BACKEND_SHA:-unknown} (${PREV_TD_ARN##*/}), frontend ${PREV_FRONTEND_SHA:-unknown}."

FAILSAFE_JSON="$(resolve_failsafe "$FAILSAFE_FILE" "$UI_BUCKET")"
FAILSAFE_SHA="$(jq -r '.sha // empty' <<<"$FAILSAFE_JSON")"
FAILSAFE_TD_ARN="$(jq -r '.taskDefinition // empty' <<<"$FAILSAFE_JSON")"
[[ "$FAILSAFE_SHA" =~ ^[0-9a-f]{40}$ && "$FAILSAFE_TD_ARN" == arn:* ]] || die "$FAILSAFE_FILE must define a 40-character sha and a task-definition ARN."
git cat-file -e "$FAILSAFE_SHA^{commit}" 2>/dev/null || die "Pinned failsafe commit $FAILSAFE_SHA is not available in this checkout."
git merge-base --is-ancestor "$FAILSAFE_SHA" "$RELEASE_SHA" \
  || die "Release $RELEASE_SHA does not descend from pinned failsafe $FAILSAFE_SHA."
# Migrations are no longer blocked outright: they must have passed the migration gate (lint + compatibility of the deployed,
# failsafe and candidate backends on the migrated schema) for exactly this commit.
if [[ -n "$(git diff --name-only "$FAILSAFE_SHA" "$RELEASE_SHA" -- server/src/main/resources/db)" ]]; then
  [[ "$MIGRATION_GATE_SHA" == "$RELEASE_SHA" ]] \
    || die "Release changes database migrations since failsafe $FAILSAFE_SHA but the migration gate did not pass for $RELEASE_SHA. Run it through the Deploy workflow (scripts/release/plan.sh + scripts/verify-migration-compat.sh); do not bypass it."
fi
aws ecr describe-images --repository-name "$ECR_REPO" --image-ids "imageTag=$FAILSAFE_SHA" >/dev/null \
  || die "Pinned failsafe image $ECR_REPO:$FAILSAFE_SHA is missing from ECR."
aws s3api head-object --bucket "$UI_BUCKET" --key "_releases/$FAILSAFE_SHA/index.html" >/dev/null \
  || die "Pinned failsafe frontend archive _releases/$FAILSAFE_SHA/index.html is missing from S3."
aws s3api head-object --bucket "$UI_BUCKET" --key "_releases/$FAILSAFE_SHA/version.json" >/dev/null \
  || die "Pinned failsafe frontend archive _releases/$FAILSAFE_SHA/version.json is missing from S3."

FAILSAFE_IMAGE="$REGISTRY/$ECR_REPO:$FAILSAFE_SHA"
task_definition_has_image "$FAILSAFE_TD_ARN" "$FAILSAFE_IMAGE" \
  || die "Pinned ECS task definition ${FAILSAFE_TD_ARN##*/} is inactive, unavailable, or does not use $FAILSAFE_IMAGE."
log "Pinned failsafe: $FAILSAFE_SHA (${FAILSAFE_TD_ARN##*/})."

# Never overwrite a newer release with an older one.
for prev in "$PREV_BACKEND_SHA" "$PREV_FRONTEND_SHA"; do
  [[ "$prev" =~ ^[0-9a-f]{40}$ && "$prev" != "$RELEASE_SHA" ]] || continue
  if git cat-file -e "$prev^{commit}" 2>/dev/null && ! git merge-base --is-ancestor "$prev" "$RELEASE_SHA"; then
    die "Live release $prev is not an ancestor of $RELEASE_SHA; refusing to overwrite a newer or unrelated release. To roll back, revert on main."
  fi
done
# ---- Rollback ----------------------------------------------------------------------------------------------------
ROLLBACK_REQUIRED=false

invalidate() {
  local id
  id="$(aws cloudfront create-invalidation --distribution-id "$CF_DISTRIBUTION_ID" --paths '/*' --query Invalidation.Id --output text)"
  log "CloudFront invalidation $id started."
  aws cloudfront wait invalidation-completed --distribution-id "$CF_DISTRIBUTION_ID" --id "$id"
}

# publish_frontend <dir>: hashed JS/CSS are immutable; everything else (index.html, version.json, ...) is always revalidated.
# index.html and version.json are uploaded last so a page never references a bundle that is not there yet.
publish_frontend() {
  local dir="$1"
  aws s3 sync "$dir" "s3://$UI_BUCKET/" --only-show-errors --exclude '*' --include '*.js' --include '*.css' \
    --cache-control "$IMMUTABLE"
  aws s3 sync "$dir" "s3://$UI_BUCKET/" --only-show-errors --exclude '*.js' --exclude '*.css' \
    --exclude index.html --exclude version.json --exclude '_releases/*' --cache-control "$REVALIDATE"
  aws s3 cp "$dir/index.html" "s3://$UI_BUCKET/index.html" --only-show-errors \
    --cache-control "$REVALIDATE" --content-type 'text/html; charset=utf-8'
  if [[ -f "$dir/version.json" ]]; then
    aws s3 cp "$dir/version.json" "s3://$UI_BUCKET/version.json" --only-show-errors \
      --cache-control "no-store" --content-type 'application/json'
  else
    # An archive from before releases were tracked has no version.json; never leave the failed release's marker behind.
    aws s3 rm "s3://$UI_BUCKET/version.json" --only-show-errors
  fi
}

wait_ecs_stable() {
  aws ecs wait services-stable --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE"
}

rollback() {
  if ! $ROLLBACK_REQUIRED; then
    log "No AWS release mutation occurred; no rollback is needed."
    return 0
  fi

  if [[ "$MIGRATIONS_APPLIED" == "true" && "$ROLLBACK_SCHEMA_VERIFIED" != "true" ]]; then
    log "NOT rolling back: production migrations were applied and the failsafe backend ($FAILSAFE_SHA) was not verified against the migrated schema, so restoring it could corrupt data. Fix forward with a new commit, or restore the pre-migration RDS snapshot (see docs/github-actions-cd.md, Database recovery)."
    return 1
  fi
  log "RESTORING pinned failsafe release $FAILSAFE_SHA. The database is not modified (the failsafe was verified against the current schema)."
  local rc=0
  aws ecs update-service --cluster "$ECS_CLUSTER" --service "$ECS_SERVICE" --task-definition "$FAILSAFE_TD_ARN" \
    --query 'service.taskDefinition' --output text || rc=1
  wait_ecs_stable || rc=1
  live_td="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE" \
    --query 'services[0].taskDefinition' --output text)" || rc=1
  [[ "${live_td:-}" == "$FAILSAFE_TD_ARN" ]] || rc=1

  local tmp
  tmp="$(mktemp -d)"
  aws s3 sync "s3://$UI_BUCKET/_releases/$FAILSAFE_SHA/" "$tmp" --only-show-errors \
    && publish_frontend "$tmp" || rc=1
  rm -rf -- "$tmp"
  invalidate || rc=1
  live_frontend_sha="$(curl -fsS --max-time 15 -H 'Cache-Control: no-cache' \
    "$SITE_URL/version.json?_=$RANDOM" | jq -r '.sha // empty')" || rc=1
  [[ "${live_frontend_sha:-}" == "$FAILSAFE_SHA" ]] || rc=1

  ((rc == 0)) && log "Pinned failsafe $FAILSAFE_SHA restored and verified." \
    || log "FAILSAFE RESTORE HAD ERRORS; inspect ECS service $ECS_CLUSTER/$ECS_SERVICE and S3 archive _releases/$FAILSAFE_SHA/."
}

on_exit() {
  local rc=$?
  trap - EXIT
  if ((rc != 0)); then
    echo "[release] Release $RELEASE_SHA FAILED." >&2
    aws logs tail "/ecs/yall-street-api" --since 15m 2>/dev/null | tail -40 >&2 || true
    rollback || true
  fi
  exit "$rc"
}
trap on_exit EXIT

# ---- Backend image -----------------------------------------------------------------------------------------------
IMAGE="$REGISTRY/$ECR_REPO:$RELEASE_SHA"
if aws ecr describe-images --repository-name "$ECR_REPO" --image-ids "imageTag=$RELEASE_SHA" >/dev/null 2>&1; then
  log "Image $IMAGE already exists; reusing it."
else
  command -v docker >/dev/null || die "docker is required."
  log "Building and pushing $IMAGE"
  (
    # Keep inherited Docker Hub credentials from breaking anonymous public base-image pulls.
    docker_config="$(mktemp -d)"
    trap 'rm -rf -- "$docker_config"' EXIT
    export DOCKER_CONFIG="$docker_config"
    aws ecr get-login-password | docker login --username AWS --password-stdin "$REGISTRY" >/dev/null
    docker build --label "org.opencontainers.image.revision=$RELEASE_SHA" -t "$IMAGE" server
    docker push "$IMAGE"
  )
fi

# ---- Frontend version marker and archive -------------------------------------------------------------------------
RELEASE_BRANCH="${RELEASE_BRANCH:-$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo unknown)}"
BUILT_AT="$(date -u -d "@$(stat -c %Y "$DIST_DIR/index.html")" +%FT%TZ)"
jq -n --arg sha "$RELEASE_SHA" --arg branch "$RELEASE_BRANCH" --arg releaseId "$RELEASE_ID" \
  --arg deployedAt "$RELEASE_DEPLOYED_AT" --arg builtAt "$BUILT_AT" \
  '{sha: $sha, branch: $branch, releaseId: $releaseId, deployedAt: $deployedAt, builtAt: $builtAt}' \
  > "$DIST_DIR/version.json"

# Keep a copy of what is live now (so it can be restored) and of the new build (so it can be re-promoted).
if [[ "$PREV_FRONTEND_SHA" =~ ^[0-9a-f]{40}$ ]]; then PREV_FRONTEND_ARCHIVE="$PREV_FRONTEND_SHA"; else PREV_FRONTEND_ARCHIVE="pre-$RELEASE_SHA"; fi
if [[ "$PREV_FRONTEND_SHA" != "$RELEASE_SHA" ]] && ! aws s3 ls "s3://$UI_BUCKET/_releases/$PREV_FRONTEND_ARCHIVE/index.html" >/dev/null 2>&1; then
  log "Archiving the live frontend as _releases/$PREV_FRONTEND_ARCHIVE/"
  aws s3 sync "s3://$UI_BUCKET/" "s3://$UI_BUCKET/_releases/$PREV_FRONTEND_ARCHIVE/" --only-show-errors --exclude '_releases/*' \
    || die "Could not archive the live frontend; aborting before changing anything."
fi
aws s3 sync "$DIST_DIR" "s3://$UI_BUCKET/_releases/$RELEASE_SHA/" --only-show-errors

# ---- Deploy backend ----------------------------------------------------------------------------------------------
NEW_TD_JSON="$(aws ecs describe-task-definition --task-definition "$PREV_TD_ARN" --query taskDefinition --output json \
  | jq --arg image "$IMAGE" --arg sha "$RELEASE_SHA" --arg releaseId "$RELEASE_ID" \
      --arg deployedAt "$RELEASE_DEPLOYED_AT" '
      (.containerDefinitions[] | select(.name == "server")) |= (
        .image = $image
        | .environment = ((.environment // [])
            | map(select(.name != "APP_VERSION" and .name != "GIT_SHA" and .name != "RELEASE_ID" and .name != "RELEASE_DEPLOYED_AT"))
            + [{name: "APP_VERSION", value: $sha}, {name: "GIT_SHA", value: $sha},
               {name: "RELEASE_ID", value: $releaseId}, {name: "RELEASE_DEPLOYED_AT", value: $deployedAt}]))
      | del(.taskDefinitionArn, .revision, .status, .requiresAttributes, .compatibilities, .registeredAt, .registeredBy, .deregisteredAt)')"
NEW_TD_ARN="$(aws ecs register-task-definition --cli-input-json "$NEW_TD_JSON" --query 'taskDefinition.taskDefinitionArn' --output text)"
log "Registered task definition ${NEW_TD_ARN##*/} (image $IMAGE)."

ROLLBACK_REQUIRED=true
aws ecs update-service --cluster "$ECS_CLUSTER" --service "$ECS_SERVICE" --task-definition "$NEW_TD_ARN" \
  --deployment-configuration 'deploymentCircuitBreaker={enable=true,rollback=true},maximumPercent=200,minimumHealthyPercent=100' \
  --query 'service.deployments[].[status,rolloutState,runningCount]' --output text
log "Waiting for ECS to stabilise (single task: brief interruption while it is replaced)..."
wait_ecs_stable || die "ECS service did not stabilise."

live_td="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE" --query 'services[0].taskDefinition' --output text)"
[[ "$live_td" == "$NEW_TD_ARN" ]] || die "ECS is running $live_td instead of $NEW_TD_ARN (the circuit breaker rolled the deployment back)."
tasks="$(aws ecs list-tasks --cluster "$ECS_CLUSTER" --service-name "$ECS_SERVICE" --desired-status RUNNING --query 'taskArns' --output json)"
[[ "$(jq length <<<"$tasks")" -ge 1 ]] || die "No running ECS task."
bad="$(aws ecs describe-tasks --cluster "$ECS_CLUSTER" --tasks $(jq -r '.[]' <<<"$tasks") \
  --query "tasks[?taskDefinitionArn!='$NEW_TD_ARN'].taskArn" --output text)"
[[ -z "$bad" ]] || die "Tasks still running an older revision: $bad"

tg_arn="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE" --query 'services[0].loadBalancers[0].targetGroupArn' --output text)"
if [[ "$tg_arn" == arn:* ]]; then
  log "Waiting for the ALB target group to report the task healthy (/actuator/health incl. PostgreSQL)."
  aws elbv2 wait target-in-service --target-group-arn "$tg_arn" || die "ALB target is not healthy."
fi

# ---- Deploy frontend ---------------------------------------------------------------------------------------------
log "Publishing frontend to s3://$UI_BUCKET/"
publish_frontend "$DIST_DIR"
invalidate

# ---- Verify ------------------------------------------------------------------------------------------------------
log "Running smoke tests against $SITE_URL"
SITE_URL="$SITE_URL" EXPECTED_SHA="$RELEASE_SHA" EXPECTED_BRANCH="$RELEASE_BRANCH" node scripts/smoke-test-aws.mjs

trap - EXIT
log "Release $RELEASE_SHA is live and verified."
