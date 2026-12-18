#!/usr/bin/env bash
# Stage 10 (runs in `post { always }`): remove only the resources created by THIS build.
# Everything is selected by the unique Compose project name / image label; unrelated containers, images,
# networks, volumes and shared development stacks are never touched.
set -uo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

case "$CI_PROJECT" in
  yallci-*) ;;
  *) warn "Refusing to clean up: CI_PROJECT '$CI_PROJECT' does not start with 'yallci-'."; exit 0 ;;
esac

log "Cleaning up resources of project $CI_PROJECT."
stop_jar

# Best effort through Compose first (all profiles), then by label for anything left over.
if docker info >/dev/null 2>&1; then
  if detect_compose 2>/dev/null; then
    ci_compose --profile app --profile kafka --profile relay --profile insights down --volumes --remove-orphans >/dev/null 2>&1 || true
  fi
  label="com.docker.compose.project=$CI_PROJECT"
  ids="$(docker ps -aq --filter "label=$label")"
  [[ -n "$ids" ]] && docker rm -f -v $ids >/dev/null 2>&1
  nets="$(docker network ls -q --filter "label=$label")"
  [[ -n "$nets" ]] && docker network rm $nets >/dev/null 2>&1
  vols="$(docker volume ls -q --filter "label=$label")"
  [[ -n "$vols" ]] && docker volume rm $vols >/dev/null 2>&1
  imgs="$(docker images -q --filter "label=com.yallstreet.ci.project=$CI_PROJECT")"
  [[ -n "$imgs" ]] && docker rmi -f $imgs >/dev/null 2>&1
fi

# Temporary runtime files; reports stay for archiving, secrets file always goes.
rm -rf "$CI_STATE_DIR/ci.env" "$CI_STATE_DIR/jar-run" "$CI_STATE_DIR/frontend-serve" "$CI_STATE_DIR/server-jar.pid"
log "Cleanup finished."
exit 0
