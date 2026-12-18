#!/usr/bin/env bash
# Stage 2: fail early, with every missing prerequisite listed at once.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

errors=()
fail() { errors+=("$1"); }

log "Validating build tools and configuration files."

for f in server/pom.xml server/Dockerfile client/app/package.json client/app/package-lock.json \
         client/app/angular.json insights/requirements.txt insights/requirements-dev.txt \
         insights/Dockerfile docker-compose.yml run-local.sh ci/docker-compose.ci.yml; do
  [[ -f "$CI_ROOT/$f" ]] || fail "Required repository file is missing: $f"
done

command -v git  >/dev/null 2>&1 || fail "git is not installed."
command -v curl >/dev/null 2>&1 || fail "curl is not installed."

if (select_java_21) 2>/dev/null; then
  select_java_21
  log "Java: $(java -version 2>&1 | head -n 1)"
else
  fail "Java 21 not found (set JAVA_21_HOME or install a JDK 21)."
fi

if [[ -x "$CI_ROOT/server/mvnw" ]] || command -v mvn >/dev/null 2>&1; then
  log "Maven: $( ( [[ -x $CI_ROOT/server/mvnw ]] && echo "wrapper" ) || mvn -v | head -n 1 )"
else
  fail "Neither server/mvnw nor mvn is available."
fi

if command -v npm >/dev/null 2>&1; then
  if node_supported; then
    log "Node: $(node --version) (meets Angular minimum)"
  else
    log "Node $(node --version 2>/dev/null || echo missing) is below Angular's minimum; a pinned Node 22.22.3 will be fetched through npm during the frontend build."
  fi
else
  fail "npm is not installed (Node.js >=22.22.3 or npm with registry access is required for Angular)."
fi

if py_msg="$( (select_python && echo "Python: $CI_PYTHON_VERSION ($CI_PYTHON_RESOLVED)") 2>&1)"; then
  log "$py_msg"
else
  fail "${py_msg#\[ci\] ERROR: }"
fi
command -v python3 >/dev/null 2>&1 || fail "python3 is not installed (used by CI helper scripts for ports and secrets)."

if command -v docker >/dev/null 2>&1; then
  if docker info >/dev/null 2>&1; then
    log "Docker: $(docker version --format '{{.Server.Version}}' 2>/dev/null)"
    if docker compose version >/dev/null 2>&1; then
      log "Compose: $(docker compose version --short)"
    else
      fail "Docker Compose v2 is not available (docker compose version failed)."
    fi
  else
    fail "The Docker daemon is not reachable by user $(id -un). Check docker.sock permissions/group membership."
  fi
else
  fail "docker is not installed."
fi

if ((${#errors[@]} > 0)); then
  printf '[ci] ERROR: environment validation failed:\n' >&2
  printf '  - %s\n' "${errors[@]}" >&2
  exit 1
fi
log "Environment validation passed."
