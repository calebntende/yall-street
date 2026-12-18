#!/usr/bin/env bash
# Shared helpers for the Jenkins pipeline scripts. Source this file; do not execute it.
# Nothing here ever prints secret values, and no script enables `set -x`.

CI_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
CI_STATE_DIR="${CI_STATE_DIR:-$CI_ROOT/.ci}"
CI_REPORT_DIR="${CI_REPORT_DIR:-$CI_STATE_DIR/reports}"
CI_COMPOSE_FILE="$CI_ROOT/ci/docker-compose.ci.yml"
mkdir -p "$CI_STATE_DIR" "$CI_REPORT_DIR"

# Names are unique per build so concurrent builds on one agent never share containers or networks.
CI_PROJECT="${CI_PROJECT:-yallci-local-$$}"
CI_DB_NAME="leap_trading"
CI_DB_USER="leap_app"
CI_SCHEMA="leap_247"
# Maven/Node are capped so a build fits on a small, shared development VM.
export MAVEN_OPTS="${MAVEN_OPTS:--Xmx768m}"
export NODE_OPTIONS="${NODE_OPTIONS:---max-old-space-size=1536}"

# Persistent, user-local scanner install and Trivy DB cache; both live outside the workspace so they survive builds.
security_tools_dir() { printf '%s' "${CI_TOOLS_DIR:-${HOME:-$CI_STATE_DIR}/.ci-tools}"; }
CI_TOOLS_DIR="$(security_tools_dir)"
export CI_TOOLS_DIR
export TRIVY_CACHE_DIR="${TRIVY_CACHE_DIR:-$CI_TOOLS_DIR/cache/trivy}"
case ":$PATH:" in *":$CI_TOOLS_DIR/bin:"*) ;; *) export PATH="$CI_TOOLS_DIR/bin:$PATH" ;; esac

log()  { printf '[ci] %s\n' "$*"; }
warn() { printf '[ci] WARNING: %s\n' "$*" >&2; }
die()  { printf '[ci] ERROR: %s\n' "$*" >&2; exit 1; }

flag() { [[ "${!1:-false}" == "true" ]]; }

require_cmd() {
  command -v "$1" >/dev/null 2>&1 || die "Required command not found on this agent: $1. ${2:-}"
}

# Bounded retry: retry <attempts> <delay-seconds> <description> <command...>
retry() {
  local attempts="$1" delay="$2" what="$3" n=1
  shift 3
  until "$@"; do
    if ((n >= attempts)); then
      warn "$what failed after $attempts attempts."
      return 1
    fi
    warn "$what failed (attempt $n/$attempts); retrying in ${delay}s."
    sleep "$delay"
    n=$((n + 1))
  done
}

# Polls a command until it succeeds. wait_for <description> <attempts> <delay-seconds> <command...>
wait_for() {
  local what="$1" attempts="$2" delay="$3" n=1
  shift 3
  until "$@" >/dev/null 2>&1; do
    if ((n >= attempts)); then
      die "$what did not become ready after $attempts checks (${delay}s apart)."
    fi
    n=$((n + 1))
    sleep "$delay"
  done
  log "$what is ready."
}

free_port() {
  python3 - <<'PY'
import socket
with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    print(s.getsockname()[1])
PY
}

select_java_21() {
  local candidate version
  local -a candidates=()
  [[ -n "${JAVA_21_HOME:-}" ]] && candidates+=("$JAVA_21_HOME")
  [[ -n "${JAVA_HOME:-}" ]] && candidates+=("$JAVA_HOME")
  for candidate in /usr/lib/jvm/* /opt/java/* /opt/jdk*; do
    [[ -d "$candidate" ]] && candidates+=("$candidate")
  done
  if command -v java >/dev/null 2>&1; then
    candidates+=("$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")")
  fi
  for candidate in "${candidates[@]}"; do
    [[ -x "$candidate/bin/java" ]] || continue
    version="$("$candidate/bin/java" -version 2>&1 | sed -nE 's/.*version "([0-9]+).*/\1/p' | head -n 1)"
    if [[ "$version" == 21 ]]; then
      export JAVA_HOME="$candidate"
      export PATH="$JAVA_HOME/bin:$PATH"
      return 0
    fi
  done
  die "Java 21 is required (pom.xml sets java.version=21). Install a JDK 21 or set JAVA_21_HOME on the agent."
}

node_supported() {
  command -v node >/dev/null 2>&1 && node -e '
    const [a, b, c] = process.versions.node.split(".").map(Number);
    const ok = (a === 22 && (b > 22 || (b === 22 && c >= 3))) || (a === 24 && b >= 15) || a >= 26;
    process.exit(ok ? 0 : 1);'
}

# Angular 22 needs Node ^22.22.3 || ^24.15.0 || >=26 (see package-lock.json engines).
# Same fallback as run-local.sh: fetch a pinned Node through npm when the agent's Node is older.
select_node() {
  node_supported && return 0
  require_cmd npm "Install Node.js >=22.22.3, or npm so a pinned Node can be fetched."
  log "Node $(node --version 2>/dev/null || echo missing) is below Angular's minimum; using Node 22.22.3 via npm."
  local node_bin
  node_bin="$(npm_config_package_lock=false npm exec --yes --package=node@22.22.3 -- node -p 'process.execPath')" \
    || die "Could not fetch Node 22.22.3 (npm registry unreachable?)."
  export PATH="$(dirname -- "$node_bin"):$PATH"
  # Distro npm launchers can hard-code their own node (e.g. #!/usr/bin/node-18); run npm/npx through the selected node.
  local npm_cli shim_dir="${CI_STATE_DIR:-${TMPDIR:-/tmp}}/node-shims"
  npm_cli="$(readlink -f "$(command -v npm)")"
  mkdir -p "$shim_dir"
  printf '#!/bin/sh\nexec "%s" "%s" "$@"\n' "$node_bin" "$npm_cli" > "$shim_dir/npm"
  chmod +x "$shim_dir/npm"
  export PATH="$shim_dir:$PATH"
  hash -r
  node_supported || die "Could not activate a Node.js version supported by Angular."
}

# Python Insights pins pydantic 2.10.6 (pydantic-core 2.27.x, PyO3 builds up to CPython 3.13); insights/Dockerfile uses 3.12.
# Supported range: 3.10 - 3.13 (starlette >= 1.0, required for security fixes, needs 3.10+). 3.12 is preferred. Newer interpreters (3.14) are rejected instead of bypassing PyO3's check.
PY_MIN_MINOR=10
PY_MAX_MINOR=13

python_version_of() { # python_version_of <exe> -> "3.12.4" (empty when the interpreter cannot run)
  "$1" -c 'import sys; print("%d.%d.%d" % sys.version_info[:3])' 2>/dev/null
}

python_supported() { # python_supported <version>
  local minor="${1#3.}"
  minor="${minor%%.*}"
  [[ "$1" == 3.* && "$minor" =~ ^[0-9]+$ ]] && ((minor >= PY_MIN_MINOR && minor <= PY_MAX_MINOR))
}

# Sets CI_PYTHON_RESOLVED / CI_PYTHON_VERSION. An explicit CI_PYTHON_EXE is never silently replaced.
select_python() {
  local candidate version
  if [[ -n "${CI_PYTHON_EXE:-}" ]]; then
    command -v "$CI_PYTHON_EXE" >/dev/null 2>&1 || die "CI_PYTHON_EXE='$CI_PYTHON_EXE' was not found on this agent."
    version="$(python_version_of "$CI_PYTHON_EXE")" || true
    python_supported "$version" \
      || die "CI_PYTHON_EXE='$CI_PYTHON_EXE' is Python ${version:-unknown}; Python Insights supports 3.$PY_MIN_MINOR-3.$PY_MAX_MINOR (3.12 preferred). Python 3.14 is not supported by pydantic-core 2.27 / PyO3."
    CI_PYTHON_RESOLVED="$(command -v "$CI_PYTHON_EXE")"
  else
    for candidate in python3.12 python3.13 python3.11 python3.10 python3; do
      command -v "$candidate" >/dev/null 2>&1 || continue
      version="$(python_version_of "$candidate")" || true
      if python_supported "$version"; then CI_PYTHON_RESOLVED="$(command -v "$candidate")"; break; fi
    done
    [[ -n "${CI_PYTHON_RESOLVED:-}" ]] \
      || die "No supported Python (3.$PY_MIN_MINOR-3.$PY_MAX_MINOR) found. Install Python 3.12 and/or set CI_PYTHON_EXE for this agent."
  fi
  CI_PYTHON_VERSION="$(python_version_of "$CI_PYTHON_RESOLVED")"
  [[ -z "${PYO3_USE_ABI3_FORWARD_COMPATIBILITY:-}" ]] \
    || die "PYO3_USE_ABI3_FORWARD_COMPATIBILITY is set; it bypasses PyO3's interpreter compatibility check and is not allowed in CI."
  "$CI_PYTHON_RESOLVED" -c 'import venv, ensurepip' >/dev/null 2>&1 \
    || die "$CI_PYTHON_RESOLVED has no venv/ensurepip module (install the python3-venv package)."
  export CI_PYTHON_RESOLVED CI_PYTHON_VERSION
}

mvn_cmd() {
  if [[ -x "$CI_ROOT/server/mvnw" ]]; then
    "$CI_ROOT/server/mvnw" -B -ntp "$@"
  else
    mvn -B -ntp "$@"
  fi
}

COMPOSE_BIN=()
detect_compose() {
  [[ ${#COMPOSE_BIN[@]} -gt 0 ]] && return 0
  if docker compose version >/dev/null 2>&1; then
    COMPOSE_BIN=(docker compose)
  elif command -v docker-compose >/dev/null 2>&1 && docker-compose version --short 2>/dev/null | grep -q '^v\?2\.'; then
    COMPOSE_BIN=(docker-compose)
  else
    die "Docker Compose v2 is not available to this user. Install the compose plugin (see docs/jenkins-ci-cd.md)."
  fi
}

# Isolated stack for this build only: unique project name, CI-only compose file.
ci_compose() {
  detect_compose
  load_ci_env
  "${COMPOSE_BIN[@]}" -p "$CI_PROJECT" -f "$CI_COMPOSE_FILE" "$@"
}

# Per-build random secrets live only in a 0600 file inside the workspace and are never echoed.
load_ci_env() {
  local env_file="$CI_STATE_DIR/ci.env"
  if [[ ! -f "$env_file" ]]; then
    (
      umask 077
      {
        echo "CI_DB_PASSWORD=$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
        echo "JWT_SECRET=$(python3 -c 'import secrets; print(secrets.token_hex(32))')"
        echo "WS_RELAY_PASSCODE=$(python3 -c 'import secrets; print(secrets.token_hex(12))')"
      } >"$env_file"
    )
  fi
  set -a
  # shellcheck disable=SC1090
  source "$env_file"
  set +a
  export CI_PROJECT
  # Never forward a developer's real Fauxnance key; CI points market data at an unreachable local URL.
  export FAUXNANCE_API_KEY="ci-placeholder-not-a-real-key"
  export FAUXNANCE_BASE_URL="http://127.0.0.1:9/v1"
}

image_tag()      { echo "${IMAGE_TAG:-local}"; }
server_image()   { echo "${SERVER_IMAGE:-yall-street-server:$(image_tag)}"; }
insights_image() { echo "${INSIGHTS_IMAGE:-yall-street-insights:$(image_tag)}"; }

psql_ci() {
  ci_compose exec -T postgres psql -U "$CI_DB_USER" -d "${PSQL_DB:-$CI_DB_NAME}" -v ON_ERROR_STOP=1 -tA "$@"
}

host_port_of() { # host_port_of <service> <container-port>
  ci_compose port "$1" "$2" | tail -n 1 | awk -F: '{print $NF}'
}

JAR_PID_FILE="$CI_STATE_DIR/server-jar.pid"

# Runs the packaged jar on the agent against the CI database. Extra KEY=VALUE args override the defaults.
start_jar() { # start_jar <port> <db-port> [KEY=VALUE...]
  local port="$1" db_port="$2"
  shift 2
  select_java_21
  load_ci_env
  [[ -f "$CI_ROOT/server/target/team-skeleton.jar" ]] || die "server/target/team-skeleton.jar is missing; the backend build stage must run first."
  # Run from a scratch dir so the app never picks up a developer's ../.env file.
  mkdir -p "$CI_STATE_DIR/jar-run"
  (
    cd "$CI_STATE_DIR/jar-run"
    env SERVER_PORT="$port" SPRING_PROFILES_ACTIVE=dev \
      DB_URL="jdbc:postgresql://127.0.0.1:$db_port/$CI_DB_NAME?currentSchema=$CI_SCHEMA" \
      DB_USERNAME="$CI_DB_USER" DB_PASSWORD="$CI_DB_PASSWORD" JWT_SECRET="$JWT_SECRET" \
      FAUXNANCE_API_KEY="$FAUXNANCE_API_KEY" FAUXNANCE_BASE_URL="$FAUXNANCE_BASE_URL" \
      APP_KAFKA_ENABLED=false PYTHON_INTELLIGENCE_ENABLED=false WS_RELAY_ENABLED=false \
      WS_ALLOWED_ORIGINS="http://localhost:4200,http://localhost:8083,http://127.0.0.1:$port" \
      "$@" \
      java -Xmx384m -jar "$CI_ROOT/server/target/team-skeleton.jar" >"$CI_STATE_DIR/server-jar.log" 2>&1 &
    echo $! >"$JAR_PID_FILE"
  )
}

stop_jar() {
  [[ -f "$JAR_PID_FILE" ]] || return 0
  local pid
  pid="$(cat "$JAR_PID_FILE")"
  if kill -0 "$pid" 2>/dev/null; then
    kill "$pid" 2>/dev/null || true
    for _ in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
    kill -9 "$pid" 2>/dev/null || true
  fi
  rm -f "$JAR_PID_FILE"
}

health_up() { # health_up <base-url>
  curl --silent --max-time 3 "$1/actuator/health" | grep -q '"status":"UP"'
}

# Fails clearly (and shows the log tail) if the jar exits before becoming healthy.
wait_for_jar() { # wait_for_jar <base-url> [attempts]
  local url="$1" attempts="${2:-60}" n
  for ((n = 1; n <= attempts; n++)); do
    health_up "$url" && { log "Backend jar is healthy at $url."; return 0; }
    if [[ -f "$JAR_PID_FILE" ]] && ! kill -0 "$(cat "$JAR_PID_FILE")" 2>/dev/null; then
      tail -n 40 "$CI_STATE_DIR/server-jar.log" >&2 || true
      die "Backend jar exited before becoming healthy."
    fi
    sleep 2
  done
  tail -n 40 "$CI_STATE_DIR/server-jar.log" >&2 || true
  die "Backend jar did not report UP at $url after $attempts checks."
}
