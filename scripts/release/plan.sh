#!/usr/bin/env bash
# Resolves the state a release is measured against, then runs the migration safety gate. Read-only against AWS.
# Outputs (GITHUB_OUTPUT when set, always echoed): deployed_sha failsafe_sha prod_profiles has_migrations
# Env: RELEASE_SHA AWS_REGION ECS_CLUSTER ECS_SERVICE UI_BUCKET; MIGRATION_REPORT (default migration-report.json)
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"
source "$ROOT_DIR/scripts/aws-release-failsafe.sh"

RELEASE_SHA="${RELEASE_SHA:?RELEASE_SHA is required}"
ECS_CLUSTER="${ECS_CLUSTER:-yall-street}"
ECS_SERVICE="${ECS_SERVICE:-api}"
UI_BUCKET="${UI_BUCKET:-yall-street-ui-003089284842}"
REPORT="${MIGRATION_REPORT:-migration-report.json}"
log() { echo "[plan] $*"; }
die() { echo "[plan] ERROR: $*" >&2; exit 1; }
emit() { echo "$1=$2"; [[ -z "${GITHUB_OUTPUT:-}" ]] || echo "$1=$2" >> "$GITHUB_OUTPUT"; }

td_arn="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE" --query 'services[0].taskDefinition' --output text)"
[[ "$td_arn" == arn:* ]] || die "ECS service $ECS_CLUSTER/$ECS_SERVICE not found."
td="$(aws ecs describe-task-definition --task-definition "$td_arn" --query taskDefinition --output json)"
image="$(jq -r '.containerDefinitions[] | select(.name == "server") | .image' <<<"$td")"
deployed_sha="${image##*:}"
[[ "$deployed_sha" =~ ^[0-9a-f]{40}$ ]] || die "Live backend image '$image' is not tagged with a full commit SHA, so the deployed schema cannot be reconstructed. Deploy a SHA-tagged release once with scripts/deploy-aws-backend.sh."
git cat-file -e "$deployed_sha^{commit}" 2>/dev/null || die "Live backend commit $deployed_sha is not in this checkout (fetch full history)."
git merge-base --is-ancestor "$deployed_sha" "$RELEASE_SHA" \
  || die "Live release $deployed_sha is not an ancestor of $RELEASE_SHA; refusing to deploy an older or unrelated commit. To roll back, revert on main."
profiles="$(jq -r '[.containerDefinitions[] | select(.name == "server") | .environment[]? | select(.name == "SPRING_PROFILES_ACTIVE") | .value][0] // ""' <<<"$td")"

failsafe_json="$(resolve_failsafe "$ROOT_DIR/scripts/failsafe-release.json" "$UI_BUCKET")"
failsafe_sha="$(jq -r '.sha // empty' <<<"$failsafe_json")"
[[ "$failsafe_sha" =~ ^[0-9a-f]{40}$ ]] || die "No valid failsafe release is pinned."
git cat-file -e "$failsafe_sha^{commit}" 2>/dev/null || die "Failsafe commit $failsafe_sha is not in this checkout."
git merge-base --is-ancestor "$failsafe_sha" "$RELEASE_SHA" || die "Release $RELEASE_SHA does not descend from failsafe $failsafe_sha."

log "Live backend $deployed_sha (profiles: ${profiles:-none}); failsafe $failsafe_sha; release $RELEASE_SHA."
emit deployed_sha "$deployed_sha"
emit failsafe_sha "$failsafe_sha"
emit prod_profiles "$profiles"

# Lint against the deployed state; contract steps are validated against the failsafe.
node scripts/release/migration-lint.mjs --base "$deployed_sha" --head "$RELEASE_SHA" --failsafe "$failsafe_sha" --output "$REPORT"
