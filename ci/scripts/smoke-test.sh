#!/usr/bin/env bash
# Stage 8: start the packaged images in an isolated Compose project and verify them end to end.
# Readiness uses container health checks and bounded polling; there are no fixed sleeps.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

cd "$CI_ROOT"
: "${IMAGE_TAG:?IMAGE_TAG must be set}"
load_ci_env
export SERVER_IMAGE="$(server_image)" INSIGHTS_IMAGE="$(insights_image)"
docker image inspect "$SERVER_IMAGE" >/dev/null 2>&1 || die "Image $SERVER_IMAGE not found; the Docker packaging stage must run first."

FRONTEND_PID=""
profiles=(--profile app)
export APP_KAFKA_ENABLED=false WS_RELAY_ENABLED=false PYTHON_INTELLIGENCE_ENABLED=false
infra=(postgres)
if flag ENABLE_KAFKA; then
  export CI_KAFKA_PORT="$(free_port)" APP_KAFKA_ENABLED=true
  profiles+=(--profile kafka); infra+=(kafka)
fi
if flag ENABLE_RABBITMQ; then
  export WS_RELAY_ENABLED=true
  profiles+=(--profile relay); infra+=(rabbitmq)
fi
if flag ENABLE_ADVANCED_INSIGHTS; then
  export PYTHON_INTELLIGENCE_ENABLED=true
  profiles+=(--profile insights); infra+=(insights)
fi

cleanup() {
  local rc=$?
  trap - EXIT
  if ((rc != 0)); then
    ci_compose "${profiles[@]}" logs --no-color --tail 120 >"$CI_REPORT_DIR/smoke-compose-logs.txt" 2>&1 || true
    warn "Smoke test failed; container logs saved to smoke-compose-logs.txt."
  fi
  [[ -n "$FRONTEND_PID" ]] && { kill "$FRONTEND_PID" 2>/dev/null || true; wait "$FRONTEND_PID" 2>/dev/null || true; }
  ci_compose "${profiles[@]}" down --volumes --remove-orphans >/dev/null 2>&1 || true
  exit "$rc"
}
trap cleanup EXIT

log "Smoke stack: ${infra[*]} + server (Kafka=$APP_KAFKA_ENABLED, RabbitMQ relay=$WS_RELAY_ENABLED, Insights=$PYTHON_INTELLIGENCE_ENABLED)"
retry 2 20 "infrastructure startup" ci_compose "${profiles[@]}" up -d --wait --wait-timeout 180 "${infra[@]}"
retry 2 20 "server startup" ci_compose "${profiles[@]}" up -d --wait --wait-timeout 240 server

server_port="$(host_port_of server 8083)"
[[ -n "$server_port" ]] || die "Server port 8083 is not published."
base="http://127.0.0.1:$server_port"

log "Backend health and startup."
wait_for "backend health endpoint" 30 2 bash -c "curl -s --max-time 3 $base/actuator/health | grep -q '\"status\":\"UP\"'"
curl --silent --fail --max-time 5 "$base/yall/hello/alice" >/dev/null || die "Public endpoint /yall/hello/alice did not respond."

log "PostgreSQL connectivity and migrations."
psql_ci -c "SELECT 1" >/dev/null || die "Cannot query PostgreSQL inside the CI project."
expected="$(find server/src/main/resources/db/migration server/src/main/resources/db/dev -name 'V*.sql' | wc -l | tr -d ' ')"
applied="$(psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE success AND type <> 'SCHEMA'")"
failed="$(psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE NOT success")"
[[ "$failed" == "0" && "$applied" == "$expected" ]] || die "Flyway history mismatch: applied=$applied expected=$expected failed=$failed."
log "Flyway: $applied/$expected migrations applied, none failed."

log "Frontend availability (production bundle served as static files)."
dist_tgz="$CI_STATE_DIR/frontend-dist.tgz"
[[ -f "$dist_tgz" ]] || die "Frontend bundle missing; the Angular build stage must run first."
serve_dir="$CI_STATE_DIR/frontend-serve"
rm -rf "$serve_dir" && mkdir -p "$serve_dir" && tar -xzf "$dist_tgz" -C "$serve_dir"
fe_port="$(free_port)"
(cd "$serve_dir/browser" && exec python3 -m http.server "$fe_port" --bind 127.0.0.1 >/dev/null 2>&1) &
FRONTEND_PID=$!
wait_for "frontend static server" 15 1 curl --silent --fail --max-time 2 "http://127.0.0.1:$fe_port/index.html"
curl --silent --fail "http://127.0.0.1:$fe_port/index.html" | grep -q '<app-root' || die "Frontend index.html does not contain <app-root>."
main_js="$(grep -o 'main-[A-Za-z0-9_-]*\.js' "$serve_dir/browser/index.html" | head -n 1)"
[[ -n "$main_js" ]] && curl --silent --fail --max-time 5 "http://127.0.0.1:$fe_port/$main_js" >/dev/null || die "Frontend main bundle is not served."

log "Authentication, trading and STOMP checks."
python3 ci/scripts/api_checks.py "$base" --label smoke --junit "$CI_REPORT_DIR/api-smoke-junit.xml"

if flag ENABLE_KAFKA; then
  sent_all() {
    local total pending
    total="$(psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.outbox_events")"
    pending="$(psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.outbox_events WHERE sent_at IS NULL")"
    [[ "$total" -gt 0 && "$pending" == "0" ]]
  }
  wait_for "Kafka outbox relay" 30 2 sent_all
fi
if flag ENABLE_ADVANCED_INSIGHTS; then
  ci_compose "${profiles[@]}" exec -T insights python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/ready', timeout=2)" \
    || die "Insights container is not ready."
fi

log "Smoke test passed."
