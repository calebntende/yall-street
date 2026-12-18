#!/usr/bin/env bash
# Stage 5: optional features. Runs only the features that were explicitly enabled; a failure in any of them
# fails the stage. Mapping to the repository's existing configuration (no new application flags):
#   ENABLE_KAFKA             -> APP_KAFKA_ENABLED=true + KAFKA_BOOTSTRAP_SERVERS (docker-compose profile `kafka`)
#   ENABLE_RABBITMQ          -> WS_RELAY_ENABLED=true + WS_RELAY_HOST/PORT/LOGIN/PASSCODE (profile `relay`)
#   ENABLE_ADVANCED_INSIGHTS -> PYTHON_INTELLIGENCE_ENABLED=true + PYTHON_INTELLIGENCE_URL (profile `insights`)
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

if ! flag ENABLE_KAFKA && ! flag ENABLE_RABBITMQ && ! flag ENABLE_ADVANCED_INSIGHTS; then
  log "No optional services enabled; the application keeps its defaults (Kafka, RabbitMQ relay and Python Insights OFF)."
  exit 0
fi

INSIGHTS_PID=""
cleanup() {
  stop_jar
  [[ -n "$INSIGHTS_PID" ]] && { kill "$INSIGHTS_PID" 2>/dev/null || true; wait "$INSIGHTS_PID" 2>/dev/null || true; }
  ci_compose --profile kafka --profile relay --profile insights down --volumes --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

load_ci_env
services=(postgres)
profiles=()
overrides=(WS_ALLOWED_ORIGINS="http://localhost:4200,http://localhost:8083")

if flag ENABLE_KAFKA; then
  export CI_KAFKA_PORT="$(free_port)"
  services+=(kafka); profiles+=(--profile kafka)
  overrides+=(APP_KAFKA_ENABLED=true KAFKA_BOOTSTRAP_SERVERS="127.0.0.1:$CI_KAFKA_PORT" KAFKA_PARTITIONS=1)
fi
if flag ENABLE_RABBITMQ; then
  services+=(rabbitmq); profiles+=(--profile relay)
fi

log "Starting optional infrastructure: ${services[*]}"
retry 2 20 "optional services startup" ci_compose "${profiles[@]}" up -d --wait --wait-timeout 180 "${services[@]}"
db_port="$(host_port_of postgres 5432)"

if flag ENABLE_RABBITMQ; then
  relay_port="$(host_port_of rabbitmq 61613)"
  [[ -n "$relay_port" ]] || die "RabbitMQ STOMP port 61613 is not published; is the rabbitmq_stomp plugin enabled?"
  wait_for "RabbitMQ STOMP listener" 30 2 bash -c "exec 3<>/dev/tcp/127.0.0.1/$relay_port"
  overrides+=(WS_RELAY_ENABLED=true WS_RELAY_HOST=127.0.0.1 WS_RELAY_PORT="$relay_port" WS_RELAY_LOGIN=leap_ci
              WS_RELAY_PASSCODE="$WS_RELAY_PASSCODE")
fi

if flag ENABLE_ADVANCED_INSIGHTS; then
  venv="$CI_STATE_DIR/venv-insights"
  [[ -x "$venv/bin/python" ]] || die "Insights virtualenv is missing; the Python build stage must run first."
  insights_port="$(free_port)"
  (cd "$CI_ROOT/insights" && exec "$venv/bin/python" -m uvicorn app.main:app --host 127.0.0.1 --port "$insights_port" \
    >"$CI_STATE_DIR/insights-optional.log" 2>&1) &
  INSIGHTS_PID=$!
  wait_for "Python Insights /ready" 30 1 curl --silent --fail --max-time 2 "http://127.0.0.1:$insights_port/ready"
  reply="$(curl --silent --fail --max-time 5 -H 'Content-Type: application/json' \
    -d '{"message":"How is my portfolio performing?"}' "http://127.0.0.1:$insights_port/api/v1/intelligence/classify-intent")" \
    || die "Python Insights classify-intent call failed."
  grep -q '"intent"' <<<"$reply" || die "Unexpected Insights response: $reply"
  overrides+=(PYTHON_INTELLIGENCE_ENABLED=true PYTHON_INTELLIGENCE_URL="http://127.0.0.1:$insights_port"
              PYTHON_INTELLIGENCE_TIMEOUT_SECONDS=5)
fi

port="$(free_port)"
start_jar "$port" "$db_port" "${overrides[@]}"
base="http://127.0.0.1:$port"
wait_for_jar "$base" 90

if flag ENABLE_KAFKA; then
  # With Kafka enabled the actuator health includes the broker, so UP above already proves connectivity.
  health="$(curl --silent --max-time 3 "$base/actuator/health")"
  log "Kafka-enabled health: $health"
fi

label="optional"
python3 "$CI_ROOT/ci/scripts/api_checks.py" "$base" --label "$label" --junit "$CI_REPORT_DIR/api-optional-junit.xml"

if flag ENABLE_KAFKA; then
  log "Verifying the transactional outbox is relayed to Kafka."
  sent_all() {
    local total pending
    total="$(psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.outbox_events")"
    pending="$(psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.outbox_events WHERE sent_at IS NULL")"
    [[ "$total" -gt 0 && "$pending" == "0" ]]
  }
  wait_for "outbox relay to drain outbox_events to Kafka" 30 2 sent_all
  topics="$(ci_compose --profile kafka exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:19092 --list)"
  [[ -n "$topics" ]] || die "Kafka has no topics although Kafka is enabled."
  log "Kafka topics: $(tr '\n' ' ' <<<"$topics")"
fi

if flag ENABLE_RABBITMQ; then
  relay_connected() {
    ci_compose --profile relay exec -T rabbitmq rabbitmqctl -q list_stomp_connections conn_name 2>/dev/null | grep -q '[0-9]:[0-9]'
  }
  wait_for "STOMP relay connection visible in RabbitMQ" 15 2 relay_connected
  conns="$(ci_compose --profile relay exec -T rabbitmq rabbitmqctl -q list_stomp_connections conn_name 2>/dev/null | grep -c '[0-9]:[0-9]' || true)"
  log "RabbitMQ reports $conns client connection(s) from the application relay."
fi

log "Optional services stage passed."
