#!/usr/bin/env bash
# Takes and VERIFIES a manual RDS snapshot before production schema changes. Snapshots are never deleted by the pipeline, so
# every migrating release leaves a restore point (tagged with the release SHA) in addition to the previous release artifacts.
# Env: RELEASE_SHA (required) RDS_INSTANCE_ID (default yall-street-db) AWS_REGION; outputs snapshot_id.
set -Eeuo pipefail

RELEASE_SHA="${RELEASE_SHA:?RELEASE_SHA is required}"
RDS_INSTANCE_ID="${RDS_INSTANCE_ID:-yall-street-db}"
log() { echo "[snapshot] $*"; }
die() { echo "[snapshot] ERROR: $*" >&2; exit 1; }
emit() { echo "$1=$2"; [[ -z "${GITHUB_OUTPUT:-}" ]] || echo "$1=$2" >> "$GITHUB_OUTPUT"; }

status="$(aws rds describe-db-instances --db-instance-identifier "$RDS_INSTANCE_ID" --query 'DBInstances[0].DBInstanceStatus' --output text)" \
  || die "Cannot describe RDS instance $RDS_INSTANCE_ID (the deploy role needs rds:DescribeDBInstances, or set vars.RDS_INSTANCE_ID)."
[[ "$status" == "available" ]] || die "RDS instance $RDS_INSTANCE_ID is '$status', not 'available'; refusing to migrate. Nothing was changed."

snapshot_id="predeploy-${RELEASE_SHA:0:12}-$(date -u +%Y%m%d%H%M%S)"
log "Creating snapshot $snapshot_id of $RDS_INSTANCE_ID."
aws rds create-db-snapshot --db-instance-identifier "$RDS_INSTANCE_ID" --db-snapshot-identifier "$snapshot_id" \
  --tags "Key=release,Value=$RELEASE_SHA" Key=purpose,Value=pre-migration Key=managed-by,Value=github-actions >/dev/null \
  || die "create-db-snapshot failed (the deploy role needs rds:CreateDBSnapshot and rds:AddTagsToResource)."
aws rds wait db-snapshot-completed --db-instance-identifier "$RDS_INSTANCE_ID" --db-snapshot-identifier "$snapshot_id" \
  || die "Snapshot $snapshot_id did not complete. Production was not modified."

read -r s_status s_instance s_type s_progress < <(aws rds describe-db-snapshots --db-snapshot-identifier "$snapshot_id" \
  --query 'DBSnapshots[0].[Status,DBInstanceIdentifier,SnapshotType,PercentProgress]' --output text)
[[ "$s_status" == "available" && "$s_instance" == "$RDS_INSTANCE_ID" && "$s_type" == "manual" && "$s_progress" == "100" ]] \
  || die "Snapshot verification failed (status=$s_status instance=$s_instance type=$s_type progress=$s_progress). Production was not modified."

log "Snapshot $snapshot_id verified (available, manual, 100%). Restore with: aws rds restore-db-instance-from-db-snapshot."
emit snapshot_id "$snapshot_id"
