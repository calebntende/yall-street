#!/usr/bin/env bash

task_definition_has_image() {
  local task_definition="$1" expected_image="$2" status actual_image

  status="$(aws ecs describe-task-definition --task-definition "$task_definition" \
    --query 'taskDefinition.status' --output text)" || return 1
  actual_image="$(aws ecs describe-task-definition --task-definition "$task_definition" \
    --query "taskDefinition.containerDefinitions[?name=='server'].image | [0]" --output text)" || return 1
  [[ "$status" == "ACTIVE" && "$actual_image" == "$expected_image" ]]
}

# resolve_failsafe <repo-pointer-file> <ui-bucket>: prints the effective failsafe JSON ({sha, taskDefinition}).
# Automatic promotion stores the pointer in s3://<bucket>/_releases/failsafe.json (no push to main needed); the repo file is
# the bootstrap and the target of manual promotion PRs. Whichever is the descendant of the other wins; ties use S3.
resolve_failsafe() {
  local file="$1" bucket="$2" remote file_sha remote_sha
  remote="$(aws s3 cp "s3://$bucket/_releases/failsafe.json" - 2>/dev/null)" || remote=""
  if ! jq -e '(.sha | test("^[0-9a-f]{40}$")) and (.taskDefinition | startswith("arn:"))' <<<"$remote" >/dev/null 2>&1; then
    cat "$file"; return
  fi
  file_sha="$(jq -r '.sha // empty' "$file")"
  remote_sha="$(jq -r '.sha' <<<"$remote")"
  if [[ "$file_sha" != "$remote_sha" ]] && git cat-file -e "$remote_sha^{commit}" 2>/dev/null \
      && git merge-base --is-ancestor "$remote_sha" "$file_sha" 2>/dev/null; then
    cat "$file"
  else
    printf '%s\n' "$remote"
  fi
}
