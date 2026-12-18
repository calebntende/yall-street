#!/usr/bin/env bash
# Runs the candidate image's Flyway runner (com.neueda.leap.migration.FlywayMigrationMain) as a ONE-OFF ECS task inside the
# service's own network, with the live task definition's database secrets. Flyway validation stays on; the runner offers no
# clean/repair. This is the only place production migrations execute and it is serialized: the caller holds the
# deploy-production concurrency group, a second migration task is refused, and Flyway takes its own database lock.
# Env: IMAGE (candidate image, required) RELEASE_SHA (required) AWS_REGION ECS_CLUSTER ECS_SERVICE; MIGRATE_COMMAND (default migrate)
set -Eeuo pipefail

IMAGE="${IMAGE:?IMAGE is required}"
RELEASE_SHA="${RELEASE_SHA:?RELEASE_SHA is required}"
ECS_CLUSTER="${ECS_CLUSTER:-yall-street}"
ECS_SERVICE="${ECS_SERVICE:-api}"
MIGRATE_COMMAND="${MIGRATE_COMMAND:-migrate}"
STARTED_BY="flyway-migrate"
log() { echo "[migrate] $*"; }
die() { echo "[migrate] ERROR: $*" >&2; exit 1; }

running="$(aws ecs list-tasks --cluster "$ECS_CLUSTER" --started-by "$STARTED_BY" --desired-status RUNNING --query 'taskArns' --output text)"
[[ -z "$running" || "$running" == "None" ]] || die "Another migration task is already running ($running). Migrations are serialized; wait for it to finish."

service="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$ECS_SERVICE" --query 'services[0]' --output json)"
live_td="$(jq -r '.taskDefinition' <<<"$service")"
[[ "$live_td" == arn:* ]] || die "ECS service $ECS_CLUSTER/$ECS_SERVICE not found."
network="$(jq -c '.networkConfiguration' <<<"$service")"
[[ "$network" != "null" ]] || die "The ECS service has no awsvpc network configuration."

# Same task definition as the live service (role, secrets, sizing), only the server container is kept and its image/command swapped.
migrate_td="$(aws ecs describe-task-definition --task-definition "$live_td" --query taskDefinition --output json \
  | jq --arg image "$IMAGE" --arg cmd "$MIGRATE_COMMAND" '
      .family |= (. + "-migrate")
      | .containerDefinitions = [.containerDefinitions[] | select(.name == "server")
          | .image = $image
          | .command = ["-Dloader.main=com.neueda.leap.migration.FlywayMigrationMain", "-cp", "app.jar",
                        "org.springframework.boot.loader.launch.PropertiesLauncher", $cmd]
          | del(.healthCheck, .dependsOn, .portMappings, .links)]
      | del(.taskDefinitionArn, .revision, .status, .requiresAttributes, .compatibilities, .registeredAt, .registeredBy, .deregisteredAt)')"
[[ "$(jq '.containerDefinitions | length' <<<"$migrate_td")" -eq 1 ]] || die "Live task definition has no 'server' container."
migrate_arn="$(aws ecs register-task-definition --cli-input-json "$migrate_td" --query 'taskDefinition.taskDefinitionArn' --output text)"
log "Registered ${migrate_arn##*/} (image $IMAGE)."

launch_args=()
if [[ "$(jq -r '.capacityProviderStrategy | length' <<<"$service")" -gt 0 ]]; then
  launch_args=(--capacity-provider-strategy "$(jq -c '.capacityProviderStrategy' <<<"$service")")
else
  launch_args=(--launch-type "$(jq -r '.launchType // "FARGATE"' <<<"$service")")
fi
task_arn="$(aws ecs run-task --cluster "$ECS_CLUSTER" --task-definition "$migrate_arn" --started-by "$STARTED_BY" \
  --network-configuration "$network" "${launch_args[@]}" --count 1 \
  --tags "key=release,value=$RELEASE_SHA" --query 'tasks[0].taskArn' --output text)"
[[ "$task_arn" == arn:* ]] || die "Could not start the migration task."
log "Migration task ${task_arn##*/} started; waiting for it to finish."

show_logs() {
  local group prefix
  group="$(jq -r '.containerDefinitions[0].logConfiguration.options["awslogs-group"] // empty' <<<"$migrate_td")"
  prefix="$(jq -r '.containerDefinitions[0].logConfiguration.options["awslogs-stream-prefix"] // empty' <<<"$migrate_td")"
  [[ -n "$group" && -n "$prefix" ]] || { log "No awslogs configuration; check the ECS console for task ${task_arn##*/}."; return 0; }
  aws logs get-log-events --log-group-name "$group" --log-stream-name "$prefix/server/${task_arn##*/}" \
    --query 'events[].message' --output text 2>/dev/null | tr '\t' '\n' || true
}

aws ecs wait tasks-stopped --cluster "$ECS_CLUSTER" --tasks "$task_arn" || { show_logs >&2; die "Migration task did not stop in time; production schema state must be inspected before retrying."; }
read -r exit_code reason < <(aws ecs describe-tasks --cluster "$ECS_CLUSTER" --tasks "$task_arn" \
  --query "tasks[0].containers[0].[exitCode,reason]" --output text)
show_logs
if [[ "$exit_code" != "0" ]]; then
  die "Migration failed (exit code $exit_code ${reason:-}). Flyway DDL is transactional, so the failed migration was rolled back; the running backend and database are unchanged. Fix the migration in a new commit; do not edit applied versions."
fi
log "Migrations applied and validated."
