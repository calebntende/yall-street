#!/usr/bin/env bash
# Verifies that a live, smoke-tested release may become the new pinned failsafe and rewrites
# scripts/failsafe-release.json (the caller commits it through a reviewed PR). Read-only against AWS; nothing is deployed
# or deleted and the database is never touched.
# Env: CANDIDATE_SHA (required) AWS_REGION AWS_ACCOUNT_ID ECR_REPO ECS_CLUSTER ECS_SERVICE UI_BUCKET SITE_URL
#      DB_COMPATIBILITY_EVIDENCE (required when the candidate's migrations differ from the current failsafe's)
#      PROMOTE_DRY_RUN=true (verify only, do not write anything)
#      PROMOTE_TARGET=file (default; rewrite scripts/failsafe-release.json for a reviewed PR) | s3 (publish the pointer to
#      s3://<UI_BUCKET>/_releases/failsafe.json, used by the automatic promotion in deploy.yml) | both
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
source "$ROOT_DIR/scripts/aws-release-failsafe.sh"

FAILSAFE_FILE="$ROOT_DIR/scripts/failsafe-release.json"
CANDIDATE_SHA="${CANDIDATE_SHA:-}"
AWS_REGION="${AWS_REGION:-us-east-1}"
AWS_ACCOUNT_ID="${AWS_ACCOUNT_ID:-003089284842}"
ECR_REPO="${ECR_REPO:-yall-street-api}"
ECS_CLUSTER="${ECS_CLUSTER:-yall-street}"
ECS_SERVICE="${ECS_SERVICE:-api}"
UI_BUCKET="${UI_BUCKET:-yall-street-ui-003089284842}"
SITE_URL="${SITE_URL:-https://d2qgn7v42nhsyz.cloudfront.net}"
DB_DIR="server/src/main/resources/db"
REGISTRY="${AWS_ACCOUNT_ID}.dkr.ecr.${AWS_REGION}.amazonaws.com"
export AWS_REGION AWS_DEFAULT_REGION="$AWS_REGION"

log() { echo "[promote] $*"; }
die() { echo "[promote] ERROR: $*" >&2; exit 1; }

[[ "$CANDIDATE_SHA" =~ ^[0-9a-f]{40}$ ]] || die "CANDIDATE_SHA must be a full 40-character commit SHA."
for tool in aws jq curl git; do command -v "$tool" >/dev/null || die "$tool is required."; done
CURRENT_SHA="$(resolve_failsafe "$FAILSAFE_FILE" "$UI_BUCKET" | jq -r '.sha')"
git cat-file -e "$CANDIDATE_SHA^{commit}" 2>/dev/null || die "Candidate commit is not in this checkout (fetch full history)."
git cat-file -e "$CURRENT_SHA^{commit}" 2>/dev/null || die "Current failsafe commit is not in this checkout."

if [[ "$CANDIDATE_SHA" == "$CURRENT_SHA" ]]; then
  [[ "${PROMOTE_SKIP_IF_CURRENT:-false}" == "true" ]] && { log "Candidate is already the failsafe; nothing to promote."; exit 0; }
  die "Candidate is already the failsafe."
fi
git merge-base --is-ancestor "$CURRENT_SHA" "$CANDIDATE_SHA" || die "Candidate does not descend from the current failsafe."
git fetch --quiet origin main 2>/dev/null || true
git merge-base --is-ancestor "$CANDIDATE_SHA" origin/main || die "Candidate is not on main."

# The candidate must be the verified release serving production right now: backend and frontend both on it.
caller_account="$(aws sts get-caller-identity --query Account --output text)" || die "AWS credentials are not configured."
[[ "$caller_account" == "$AWS_ACCOUNT_ID" ]] || die "Credentials are for account $caller_account, expected $AWS_ACCOUNT_ID."
LIVE_TD_ARN="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE" \
  --query 'services[0].taskDefinition' --output text)"
[[ "$LIVE_TD_ARN" == arn:* ]] || die "ECS service $ECS_CLUSTER/$ECS_SERVICE not found."
CANDIDATE_IMAGE="$REGISTRY/$ECR_REPO:$CANDIDATE_SHA"
task_definition_has_image "$LIVE_TD_ARN" "$CANDIDATE_IMAGE" \
  || die "Live backend task definition ${LIVE_TD_ARN##*/} is not running $CANDIDATE_IMAGE."
live_frontend="$(curl -fsS --max-time 15 -H 'Cache-Control: no-cache' "$SITE_URL/version.json?_=$RANDOM" | jq -r '.sha // empty')" \
  || die "Could not read $SITE_URL/version.json."
[[ "$live_frontend" == "$CANDIDATE_SHA" ]] || die "Live frontend is $live_frontend, not $CANDIDATE_SHA."

# Rollback artifacts must exist and be retrievable.
aws ecr describe-images --repository-name "$ECR_REPO" --image-ids "imageTag=$CANDIDATE_SHA" >/dev/null \
  || die "Image $ECR_REPO:$CANDIDATE_SHA is missing from ECR."
for f in index.html version.json; do
  aws s3api head-object --bucket "$UI_BUCKET" --key "_releases/$CANDIDATE_SHA/$f" >/dev/null \
    || die "Frontend archive _releases/$CANDIDATE_SHA/$f is missing from S3."
done
archived="$(aws s3 cp "s3://$UI_BUCKET/_releases/$CANDIDATE_SHA/version.json" - | jq -r '.sha // empty')"
[[ "$archived" == "$CANDIDATE_SHA" ]] || die "Archived frontend version.json reports $archived."

# Database compatibility. The live schema was migrated by the candidate or an earlier release, so the candidate's migrations
# must be exactly main's (never behind) and, if they differ from the current failsafe's, a human must attest that the candidate
# was verified against the migrated schema.
if [[ -n "$(git diff --name-only "$CANDIDATE_SHA" origin/main -- "$DB_DIR")" ]]; then
  die "Main has migrations the candidate lacks; promote a release that contains the full migration history."
fi
if [[ -n "$(git diff --name-only "$CURRENT_SHA" "$CANDIDATE_SHA" -- "$DB_DIR")" ]]; then
  [[ -n "${DB_COMPATIBILITY_EVIDENCE// }" ]] \
    || die "Candidate changes database migrations since the current failsafe; DB_COMPATIBILITY_EVIDENCE (link or notes on the verification against the migrated schema) is required."
  log "Migrations changed since the current failsafe; evidence: $DB_COMPATIBILITY_EVIDENCE"
fi

log "Candidate $CANDIDATE_SHA verified (task definition ${LIVE_TD_ARN##*/}, image, frontend archive, migrations)."
if [[ "${PROMOTE_DRY_RUN:-false}" == "true" ]]; then log "Dry run: $FAILSAFE_FILE not changed."; exit 0; fi
pointer="$(jq -n --arg sha "$CANDIDATE_SHA" --arg td "$LIVE_TD_ARN" --arg at "$(date -u +%FT%TZ)" \
  '{sha: $sha, taskDefinition: $td, promotedAt: $at}')"
case "${PROMOTE_TARGET:-file}" in
  file|s3|both) ;;
  *) die "PROMOTE_TARGET must be file, s3 or both." ;;
esac
if [[ "${PROMOTE_TARGET:-file}" != "s3" ]]; then
  jq -n --arg sha "$CANDIDATE_SHA" --arg td "$LIVE_TD_ARN" '{sha: $sha, taskDefinition: $td}' > "$FAILSAFE_FILE"
  log "Wrote $FAILSAFE_FILE."
fi
if [[ "${PROMOTE_TARGET:-file}" != "file" ]]; then
  # Keep every previous pointer; the history object is never overwritten or deleted.
  aws s3 cp - "s3://$UI_BUCKET/_releases/failsafe-history/$(date -u +%Y%m%dT%H%M%SZ)-$CANDIDATE_SHA.json" --only-show-errors <<<"$pointer"
  aws s3 cp - "s3://$UI_BUCKET/_releases/failsafe.json" --only-show-errors --content-type application/json <<<"$pointer"
  log "Published failsafe pointer s3://$UI_BUCKET/_releases/failsafe.json."
fi
