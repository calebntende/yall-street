#!/usr/bin/env bash
set -Eeuo pipefail

source "$(dirname "${BASH_SOURCE[0]}")/aws-release-failsafe.sh"

expected_arn="arn:aws:ecs:us-east-1:003089284842:task-definition/yall-street-api:6"
expected_image="003089284842.dkr.ecr.us-east-1.amazonaws.com/yall-street-api:6f2ac30a515381ee02ff1a43d3164ca26bc45c54"

aws() {
  case "$*" in
    *"--query taskDefinition.status"*)
      if [[ "$*" == *"yall-street-api:6"* ]]; then printf '%s\n' ACTIVE; else printf '%s\n' INACTIVE; fi
      ;;
    *"--query taskDefinition.containerDefinitions"*)
      if [[ "$*" == *"yall-street-api:6"* ]]; then printf '%s\n' "$expected_image"; else printf '%s\n' "different-image"; fi
      ;;
    *) return 1 ;;
  esac
}

task_definition_has_image "$expected_arn" "$expected_image"

if task_definition_has_image "arn:aws:ecs:us-east-1:003089284842:task-definition/yall-street-api:7" "$expected_image"; then
  echo "Expected validation to fail for a task definition with a different image." >&2
  exit 1
fi

aws() {
  printf '%s\n' INACTIVE
}
if task_definition_has_image "$expected_arn" "$expected_image"; then
  echo "Expected validation to fail for an inactive task definition." >&2
  exit 1
fi

# resolve_failsafe: the newer of the repo pointer and the S3 pointer wins; invalid S3 data falls back to the repo file.
repo="$(mktemp -d)"; trap 'rm -rf "$repo"' EXIT
git -C "$repo" init -q; git -C "$repo" config user.email t@t; git -C "$repo" config user.name t
git -C "$repo" commit -q --allow-empty -m one; old="$(git -C "$repo" rev-parse HEAD)"
git -C "$repo" commit -q --allow-empty -m two; new="$(git -C "$repo" rev-parse HEAD)"
pointer() { printf '{"sha":"%s","taskDefinition":"arn:aws:ecs:us-east-1:1:task-definition/x:%s"}' "$1" "$2"; }
pointer "$old" 1 > "$repo/file.json"
sha_of() { (cd "$repo" && resolve_failsafe "$repo/file.json" bucket | jq -r .sha); }

aws() { pointer "$new" 2; }
[[ "$(sha_of)" == "$new" ]] || { echo "Expected the newer S3 pointer to win." >&2; exit 1; }
aws() { echo "not json"; }
[[ "$(sha_of)" == "$old" ]] || { echo "Expected fallback to the repo file for an invalid S3 pointer." >&2; exit 1; }
aws() { return 1; }
[[ "$(sha_of)" == "$old" ]] || { echo "Expected fallback to the repo file when S3 has no pointer." >&2; exit 1; }
pointer "$new" 3 > "$repo/file.json"
aws() { pointer "$old" 2; }
[[ "$(sha_of)" == "$new" ]] || { echo "Expected a newer repo pointer to beat an older S3 pointer." >&2; exit 1; }

echo "Pinned task-definition validation tests passed."
