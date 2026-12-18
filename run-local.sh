#!/usr/bin/env bash
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"

IS_WINDOWS=0
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) IS_WINDOWS=1 ;;
esac

if [[ -f "$ROOT_DIR/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$ROOT_DIR/.env"
  set +a
fi

usage() {
  echo "Usage: bash ./run-local.sh [--with-insights]"
}

if [[ $# -gt 1 ]]; then
  usage >&2
  exit 2
fi
case "${1:-}" in
  "") ;;
  --with-insights) PYTHON_INTELLIGENCE_ENABLED=true ;;
  -h|--help)
    usage
    exit 0
    ;;
  *)
    usage >&2
    exit 2
    ;;
esac

if [[ -z "${FAUXNANCE_API_KEY:-}" ]]; then
  echo "FAUXNANCE_API_KEY is not set. Copy .env.example to .env and add your own Fauxnance API key." >&2
  exit 1
fi

COMPOSE=()
SERVER_PID=""
CLIENT_PID=""
INSIGHTS_PID=""

cleanup() {
  local status=$?
  trap - EXIT

  if [[ -n "$CLIENT_PID" ]]; then
    kill "$CLIENT_PID" 2>/dev/null || true
    wait "$CLIENT_PID" 2>/dev/null || true
  fi
  if [[ -n "$SERVER_PID" ]]; then
    kill "$SERVER_PID" 2>/dev/null || true
    wait "$SERVER_PID" 2>/dev/null || true
  fi
  if [[ -n "$INSIGHTS_PID" ]]; then
    kill "$INSIGHTS_PID" 2>/dev/null || true
    wait "$INSIGHTS_PID" 2>/dev/null || true
  fi

  exit "$status"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

require_command() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "Required command not found: $1" >&2
    exit 1
  fi
}

select_java_21() {
  local candidate version
  local -a candidates=()

  if [[ -n "${JAVA_21_HOME:-}" ]]; then
    candidates+=("$JAVA_21_HOME")
  fi
  if [[ -n "${JAVA_HOME:-}" ]]; then
    candidates+=("$JAVA_HOME")
  fi
  if command -v /usr/libexec/java_home >/dev/null 2>&1; then
    candidate="$(/usr/libexec/java_home -v 21 2>/dev/null)" && candidates+=("$candidate")
  fi
  for candidate in /usr/lib/jvm/* /opt/java/* /Library/Java/JavaVirtualMachines/*/Contents/Home \
    "/c/Program Files/Java"/* "/c/Program Files/Eclipse Adoptium"/* "/c/Program Files/Microsoft"/* \
    "/c/Program Files/Amazon Corretto"/* "/c/Program Files/Zulu"/*; do
    [[ -d "$candidate" ]] && candidates+=("$candidate")
  done

  for candidate in "${candidates[@]}"; do
    if [[ $IS_WINDOWS -eq 1 && "$candidate" =~ ^[A-Za-z]:[\\/] ]]; then
      candidate="$(cygpath -u "$candidate")"
    fi
    [[ -x "$candidate/bin/java" || -x "$candidate/bin/java.exe" ]] || continue
    version="$("$candidate/bin/java" -version 2>&1 | sed -nE 's/.*version "([0-9]+).*/\1/p' | head -n 1)"
    if [[ "$version" == 21 ]]; then
      export JAVA_HOME="$candidate"
      export PATH="$JAVA_HOME/bin:$PATH"
      echo "Using Java 21 from $JAVA_HOME."
      return
    fi
  done

  echo "Java 21 is required. Install a JDK 21 or set JAVA_21_HOME to its installation directory." >&2
  exit 1
}

select_java_21

for command in java mvn npm curl node; do
  require_command "$command"
done

node_is_angular_supported() {
  node -e '
    const [major, minor, patch] = process.versions.node.split(".").map(Number);
    const supported = (major === 22 && (minor > 22 || (minor === 22 && patch >= 3)))
      || (major === 24 && (minor > 15 || (minor === 15 && patch >= 0)))
      || major >= 26;
    process.exit(supported ? 0 : 1);
  '
}

if ! node_is_angular_supported; then
  echo "Node $(node --version) is below Angular CLI's minimum; preparing Node 22.22.3 in the npm cache..."
  NODE_BIN="$(npm_config_package_lock=false npm exec --yes --package=node@22.22.3 -- node -p 'process.execPath')"
  if [[ $IS_WINDOWS -eq 1 ]]; then
    NODE_BIN="$(cygpath -u "$NODE_BIN")"
  fi
  export PATH="$(dirname -- "$NODE_BIN"):$PATH"
  if ! node_is_angular_supported; then
    echo "Could not activate a Node.js version supported by Angular CLI." >&2
    exit 1
  fi
  echo "Using Node $(node --version) for the frontend."
fi

docker_engine_ready() {
  command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1
}

if command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1 && docker_engine_ready; then
  COMPOSE=(docker compose -f "$ROOT_DIR/docker-compose.yml")
elif command -v docker-compose >/dev/null 2>&1 && docker-compose version >/dev/null 2>&1 && docker_engine_ready; then
  COMPOSE=(docker-compose -f "$ROOT_DIR/docker-compose.yml")
fi

if [[ ! -d "$ROOT_DIR/client/app/node_modules" ]]; then
  echo "Installing Angular dependencies..."
  (cd "$ROOT_DIR/client/app" && npm ci)
fi

brokers_default=true
if [[ $IS_WINDOWS -eq 1 && ${#COMPOSE[@]} -eq 0 ]]; then
  brokers_default=false
  echo "Windows without Docker Compose detected; Kafka and the RabbitMQ relay default to off (set APP_KAFKA_ENABLED / WS_RELAY_ENABLED in .env to override)."
fi

kafka_enabled="${APP_KAFKA_ENABLED:-$brokers_default}"
kafka_enabled="${kafka_enabled,,}"
if [[ "$kafka_enabled" != "true" && "$kafka_enabled" != "false" ]]; then
  echo "APP_KAFKA_ENABLED must be true or false (received: $APP_KAFKA_ENABLED)." >&2
  exit 1
fi
export APP_KAFKA_ENABLED="$kafka_enabled"
export KAFKA_BOOTSTRAP_SERVERS="${KAFKA_BOOTSTRAP_SERVERS:-localhost:9092}"

ws_relay_enabled="${WS_RELAY_ENABLED:-$brokers_default}"
ws_relay_enabled="${ws_relay_enabled,,}"
if [[ "$ws_relay_enabled" != "true" && "$ws_relay_enabled" != "false" ]]; then
  echo "WS_RELAY_ENABLED must be true or false (received: $WS_RELAY_ENABLED)." >&2
  exit 1
fi
export WS_RELAY_ENABLED="$ws_relay_enabled"
export WS_RELAY_HOST="${WS_RELAY_HOST:-localhost}"
export WS_RELAY_PORT="${WS_RELAY_PORT:-61613}"
export WS_RELAY_VIRTUAL_HOST="${WS_RELAY_VIRTUAL_HOST:-/}"
export WS_RELAY_LOGIN="${WS_RELAY_LOGIN:-leap_local}"
export WS_RELAY_PASSCODE="${WS_RELAY_PASSCODE:-local-only-change-me}"

stomp_relay_ready() {
  local relay_fd response
  if ! exec {relay_fd}<>"/dev/tcp/$WS_RELAY_HOST/$WS_RELAY_PORT"; then
    return 1
  fi

  if ! printf 'CONNECT\naccept-version:1.2,1.1,1.0\nhost:%s\nlogin:%s\npasscode:%s\nheart-beat:0,0\n\n\0' \
    "$WS_RELAY_VIRTUAL_HOST" "$WS_RELAY_LOGIN" "$WS_RELAY_PASSCODE" >&"$relay_fd"; then
    exec {relay_fd}>&-
    return 1
  fi

  # A broker that is still starting may reset the connection; treat that as "not ready" without bash's read error.
  if IFS= read -r -t 2 -d '' response <&"$relay_fd" 2>/dev/null && [[ "$response" == CONNECTED* ]]; then
    printf 'DISCONNECT\n\n\0' >&"$relay_fd" || true
    exec {relay_fd}>&-
    return 0
  fi

  exec {relay_fd}>&-
  return 1
}

local_database_ready() {
  local port="$1"
  if command -v pg_isready >/dev/null 2>&1; then
    pg_isready -h 127.0.0.1 -p "$port" >/dev/null 2>&1
  else
    (echo > "/dev/tcp/127.0.0.1/$port") >/dev/null 2>&1
  fi
}

database_port="${LOCAL_DB_PORT:-5432}"
database_ready=0
if [[ ${#COMPOSE[@]} -gt 0 ]]; then
  database_port=5433
  echo "Starting PostgreSQL with Docker Compose..."
  "${COMPOSE[@]}" up -d postgres

  for ((attempt = 1; attempt <= 30; attempt++)); do
    if "${COMPOSE[@]}" exec -T postgres pg_isready -U leap_app -d leap_trading >/dev/null 2>&1; then
      database_ready=1
      break
    fi
    sleep 1
  done
else
  if [[ -z "${LOCAL_DB_PORT:-}" ]]; then
    if ! local_database_ready "$database_port" && local_database_ready 5433; then
      database_port=5433
    fi
  fi
  echo "Docker Compose is unavailable or the Docker daemon is not running; using local PostgreSQL on port $database_port..."
  for ((attempt = 1; attempt <= 30; attempt++)); do
    if local_database_ready "$database_port"; then
      database_ready=1
      break
    fi
    sleep 1
  done
fi

if [[ "$database_ready" -ne 1 ]]; then
  echo "PostgreSQL did not become ready on port $database_port." >&2
  exit 1
fi

if [[ "$kafka_enabled" == "true" ]]; then
  kafka_ready=0
  if [[ ${#COMPOSE[@]} -gt 0 ]]; then
    echo "Starting Kafka with Docker Compose..."
    "${COMPOSE[@]}" --profile kafka up -d kafka
    for ((attempt = 1; attempt <= 60; attempt++)); do
      if "${COMPOSE[@]}" --profile kafka exec -T kafka \
        /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9092 >/dev/null 2>&1; then
        kafka_ready=1
        break
      fi
      sleep 1
    done
  else
    echo "Docker Compose is unavailable or the Docker daemon is not running; checking for a local Kafka broker on port 9092..."
    for ((attempt = 1; attempt <= 30; attempt++)); do
      if (echo > /dev/tcp/127.0.0.1/9092) >/dev/null 2>&1; then
        kafka_ready=1
        break
      fi
      sleep 1
    done
  fi

  if [[ "$kafka_ready" -ne 1 ]]; then
    echo "Kafka did not become ready at $KAFKA_BOOTSTRAP_SERVERS. Start Docker Compose or set APP_KAFKA_ENABLED=false in .env." >&2
    exit 1
  fi
else
  echo "Kafka is disabled (APP_KAFKA_ENABLED=false)."
fi

if [[ "$ws_relay_enabled" == "true" ]]; then
  relay_ready=0
  if [[ ${#COMPOSE[@]} -gt 0 ]]; then
    echo "Starting RabbitMQ with the STOMP plugin..."
    "${COMPOSE[@]}" --profile relay up -d rabbitmq
    for ((attempt = 1; attempt <= 60; attempt++)); do
      if "${COMPOSE[@]}" --profile relay exec -T rabbitmq rabbitmq-diagnostics -q ping >/dev/null 2>&1 \
        && stomp_relay_ready; then
        relay_ready=1
        break
      fi
      sleep 1
    done
  else
    echo "Docker Compose is unavailable or the Docker daemon is not running; checking for a local RabbitMQ STOMP broker on $WS_RELAY_HOST:$WS_RELAY_PORT..."
    for ((attempt = 1; attempt <= 30; attempt++)); do
      if stomp_relay_ready; then
        relay_ready=1
        break
      fi
      sleep 1
    done
  fi

  if [[ "$relay_ready" -ne 1 ]]; then
    echo "RabbitMQ STOMP relay did not accept a connection with the configured settings at $WS_RELAY_HOST:$WS_RELAY_PORT. Check the broker, virtual host, and relay credentials, or set WS_RELAY_ENABLED=false in .env." >&2
    exit 1
  fi
else
  echo "RabbitMQ STOMP relay is disabled (WS_RELAY_ENABLED=false)."
fi

python_intelligence_enabled="${PYTHON_INTELLIGENCE_ENABLED:-false}"
python_intelligence_enabled="${python_intelligence_enabled,,}"
if [[ "$python_intelligence_enabled" != "true" && "$python_intelligence_enabled" != "false" ]]; then
  echo "PYTHON_INTELLIGENCE_ENABLED must be true or false (received: $PYTHON_INTELLIGENCE_ENABLED)." >&2
  exit 1
fi
export PYTHON_INTELLIGENCE_ENABLED="$python_intelligence_enabled"
export INSIGHTS_HOST="${INSIGHTS_HOST:-127.0.0.1}"
export INSIGHTS_PORT="${INSIGHTS_PORT:-8000}"
export PYTHON_INTELLIGENCE_URL="${PYTHON_INTELLIGENCE_URL:-http://localhost:$INSIGHTS_PORT}"
export PYTHON_INTELLIGENCE_TIMEOUT_SECONDS="${PYTHON_INTELLIGENCE_TIMEOUT_SECONDS:-5}"

if [[ "$python_intelligence_enabled" == "true" ]]; then
  insights_python="$ROOT_DIR/insights/.venv/bin/python"
  if [[ ! -x "$insights_python" ]]; then
    insights_python="$ROOT_DIR/insights/.venv/Scripts/python.exe"
  fi
  if [[ ! -x "$insights_python" ]]; then
    insights_python="$(command -v python3 || command -v python || true)"
  fi
  if [[ -z "$insights_python" || ! -x "$insights_python" ]]; then
    echo "Python intelligence was enabled, but Python 3 is unavailable; continuing with Java Insights." >&2
    python_intelligence_enabled=false
  else
    echo "Starting optional Python Insights service..."
    (
      cd "$ROOT_DIR/insights"
      exec "$insights_python" -m uvicorn app.main:app --host "$INSIGHTS_HOST" --port "$INSIGHTS_PORT"
    ) &
    INSIGHTS_PID=$!
    insights_ready=0
    for ((attempt = 1; attempt <= 10; attempt++)); do
      if curl --silent --fail --max-time 1 "$PYTHON_INTELLIGENCE_URL/ready" >/dev/null; then
        insights_ready=1
        if ! kill -0 "$INSIGHTS_PID" 2>/dev/null; then
          INSIGHTS_PID=""
        fi
        break
      fi
      if ! kill -0 "$INSIGHTS_PID" 2>/dev/null; then
        break
      fi
      sleep 1
    done
    if [[ "$insights_ready" -ne 1 ]]; then
      echo "Python Insights is unavailable; continuing with Java Insights only." >&2
      if kill -0 "$INSIGHTS_PID" 2>/dev/null; then
        kill "$INSIGHTS_PID" 2>/dev/null || true
        wait "$INSIGHTS_PID" 2>/dev/null || true
      fi
      INSIGHTS_PID=""
      python_intelligence_enabled=false
    fi
  fi
fi

export PYTHON_INTELLIGENCE_ENABLED="$python_intelligence_enabled"
if [[ "$python_intelligence_enabled" != "true" ]]; then
  echo "Python intelligence is disabled (PYTHON_INTELLIGENCE_ENABLED=false)."
fi

API_HEALTH_URL="http://127.0.0.1:8083/yall/hello/alice"

listener_pids() {
  local port="$1"
  if [[ $IS_WINDOWS -eq 1 ]]; then
    netstat -ano 2>/dev/null | tr -d '\r' \
      | awk -v p=":$port" '$1 == "TCP" && $4 == "LISTENING" && $2 ~ p "$" { print $5 }' | sort -u || true
  elif command -v lsof >/dev/null 2>&1; then
    lsof -t -nP -iTCP:"$port" -sTCP:LISTEN 2>/dev/null | sort -u || true
  else
    ss -H -ltnp "sport = :$port" 2>/dev/null | grep -o 'pid=[0-9]*' | cut -d= -f2 | sort -u || true
  fi
}

api_reused=0
client_reused=0
if [[ -n "$(listener_pids 8083)" ]]; then
  if curl --silent --fail --max-time 2 "$API_HEALTH_URL" >/dev/null; then
    echo "Reusing the API already running on port 8083."
    api_reused=1
  else
    echo "Port 8083 is already in use by a service that is not the Y'all Street API; leaving it untouched." >&2
    exit 1
  fi
fi
if [[ -n "$(listener_pids 4200)" ]]; then
  if curl --silent --fail --max-time 2 "http://127.0.0.1:4200/login" >/dev/null; then
    echo "Reusing the frontend already running on port 4200."
    client_reused=1
  else
    echo "Port 4200 is already in use by a service that is not the Y'all Street frontend; leaving it untouched." >&2
    exit 1
  fi
fi

if [[ "$api_reused" -ne 1 ]]; then
  echo "Starting Spring Boot API..."
  (
    cd "$ROOT_DIR/server"
    export SPRING_PROFILES_ACTIVE="${SPRING_PROFILES_ACTIVE:-dev}"
    export DB_URL="${DB_URL:-jdbc:postgresql://localhost:$database_port/leap_trading?currentSchema=leap_247}"
    # .env.example points at Docker's 5433; follow the port that was actually detected.
    if [[ "$DB_URL" =~ ^(jdbc:postgresql://(localhost|127\.0\.0\.1)):([0-9]+)/(.*)$ && "${BASH_REMATCH[3]}" != "$database_port" ]]; then
      echo "DB_URL targets port ${BASH_REMATCH[3]} but PostgreSQL is on $database_port; using $database_port."
      DB_URL="${BASH_REMATCH[1]}:$database_port/${BASH_REMATCH[4]}"
    fi
    export DB_USERNAME="${DB_USERNAME:-leap_app}"
    export DB_PASSWORD="${DB_PASSWORD:-local-only-change-me}"
    # Remove stale compiled resources so renamed Flyway migrations aren't discovered twice.
    mvn -q clean process-resources
    # Dev DB only: realign Flyway checksums when an already-applied migration was edited (e.g. after a pull).
    echo "Repairing Flyway schema history..."
    mvn -q org.flywaydb:flyway-maven-plugin:11.7.2:repair \
      -Dflyway.url="$DB_URL" \
      -Dflyway.user="$DB_USERNAME" \
      -Dflyway.password="$DB_PASSWORD" \
      -Dflyway.schemas=leap_247 \
      -Dflyway.defaultSchema=leap_247 \
      -Dflyway.locations=classpath:db/migration,classpath:db/dev \
      || echo "Flyway repair skipped (continuing)." >&2
    exec mvn spring-boot:run
  ) &
  SERVER_PID=$!

  api_ready=0
  for ((attempt = 1; attempt <= 180; attempt++)); do
    if curl --silent --fail "$API_HEALTH_URL" >/dev/null; then
      api_ready=1
      break
    fi
    if ! kill -0 "$SERVER_PID" 2>/dev/null; then
      echo "The Spring Boot API exited before becoming ready." >&2
      exit 1
    fi
    sleep 1
  done

  if [[ "$api_ready" -ne 1 ]]; then
    echo "The Spring Boot API did not become ready in time." >&2
    exit 1
  fi
fi

if [[ "$api_reused" -eq 1 && "$ws_relay_enabled" == "true" ]]; then
  echo "The existing API was reused; confirm it was started with WS_RELAY_ENABLED=true and matching RabbitMQ relay settings."
fi

if [[ "$client_reused" -ne 1 ]]; then
  echo "Starting Angular frontend..."
  (
    cd "$ROOT_DIR/client/app"
    exec npm start -- --host 127.0.0.1
  ) &
  CLIENT_PID=$!
fi

echo
echo "Frontend: http://127.0.0.1:4200/login"
echo "API:      http://127.0.0.1:8083"
echo "Database: localhost:$database_port/leap_trading"
if [[ "$python_intelligence_enabled" == "true" ]]; then
  echo "Insights: $PYTHON_INTELLIGENCE_URL"
fi
if [[ "$kafka_enabled" == "true" ]]; then
  echo "Kafka:    $KAFKA_BOOTSTRAP_SERVERS"
  if [[ "$ws_relay_enabled" == "true" ]]; then
    echo "RabbitMQ: $WS_RELAY_HOST:$WS_RELAY_PORT (STOMP relay)"
    echo "Press Ctrl+C to stop API and frontend. PostgreSQL, Kafka, and RabbitMQ stay running."
  else
    echo "Press Ctrl+C to stop API and frontend. PostgreSQL and Kafka stay running."
  fi
else
  if [[ "$ws_relay_enabled" == "true" ]]; then
    echo "RabbitMQ: $WS_RELAY_HOST:$WS_RELAY_PORT (STOMP relay)"
    echo "Press Ctrl+C to stop API and frontend. PostgreSQL and RabbitMQ stay running."
  else
    echo "Press Ctrl+C to stop API and frontend. PostgreSQL stays running."
  fi
fi

while true; do
  if [[ -n "$INSIGHTS_PID" ]] && ! kill -0 "$INSIGHTS_PID" 2>/dev/null; then
    echo "Python Insights stopped; Java Insights will continue with its existing capabilities." >&2
    INSIGHTS_PID=""
  fi
  if [[ -n "$SERVER_PID" ]] && ! kill -0 "$SERVER_PID" 2>/dev/null; then
    echo "The Spring Boot API stopped." >&2
    exit 1
  fi
  if [[ -n "$CLIENT_PID" ]] && ! kill -0 "$CLIENT_PID" 2>/dev/null; then
    echo "The Angular frontend stopped." >&2
    exit 1
  fi
  sleep 2
done