#!/usr/bin/env bash
# Stage 3c: Python Insights (FastAPI) tests and startup check in an isolated virtualenv.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

cd "$CI_ROOT/insights"
select_python
log "Using Python $CI_PYTHON_VERSION ($CI_PYTHON_RESOLVED)"
VENV="$CI_STATE_DIR/venv-insights"
STAMP="$CI_PYTHON_RESOLVED $CI_PYTHON_VERSION"
# The virtualenv is rebuilt whenever the interpreter (path or version) changes, so stale wheels never carry over.
if [[ -d "$VENV" && "$(cat "$VENV/.ci-interpreter" 2>/dev/null)" != "$STAMP" ]]; then
  log "Interpreter changed since the last build; recreating $VENV."
  rm -rf "$VENV"
fi
if [[ ! -d "$VENV" ]]; then
  "$CI_PYTHON_RESOLVED" -m venv "$VENV"
  printf '%s' "$STAMP" >"$VENV/.ci-interpreter"
fi
# shellcheck disable=SC1091
source "$VENV/bin/activate"
retry 3 10 "pip install" pip install --disable-pip-version-check --quiet -r requirements-dev.txt

log "Running pytest."
python -m pytest -q --junitxml="$CI_REPORT_DIR/insights-junit.xml"

log "Validating service startup."
port="$(free_port)"
INSIGHTS_HOST=127.0.0.1 INSIGHTS_PORT="$port" python -m uvicorn app.main:app --host 127.0.0.1 --port "$port" \
  >"$CI_STATE_DIR/insights-startup.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true' EXIT
for ((n = 1; n <= 20; n++)); do
  if curl --silent --fail --max-time 2 "http://127.0.0.1:$port/ready" >/dev/null; then
    log "Insights service answered /ready."
    exit 0
  fi
  kill -0 "$pid" 2>/dev/null || { cat "$CI_STATE_DIR/insights-startup.log" >&2; die "Insights exited during startup."; }
  sleep 1
done
cat "$CI_STATE_DIR/insights-startup.log" >&2
die "Insights did not answer /ready in time."
