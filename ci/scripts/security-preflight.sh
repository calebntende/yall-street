#!/usr/bin/env bash
# Security-tool preflight: runs before the expensive build stages so a missing scanner fails fast.
# 1. installs/repairs the pinned scanners (no-op when already present; set CI_SKIP_TOOL_INSTALL=true to only check),
# 2. verifies every scanner the Security stage needs and its pinned version,
# 3. refreshes the persistent Trivy vulnerability databases only when absent or past their NextUpdate time.
# Exits non-zero when anything is missing: incomplete security coverage is never treated as success.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
source "$(dirname "${BASH_SOURCE[0]}")/security-tools.env"

cd "$CI_ROOT"
report="$CI_REPORT_DIR/security-preflight.txt"
: >"$report"
problems=0
note() { printf '%s\n' "$*" | tee -a "$report"; }

if flag CI_SKIP_TOOL_INSTALL; then
  bash ci/scripts/install-security-tools.sh --check || true
else
  bash ci/scripts/install-security-tools.sh || note "install-security-tools.sh failed; see the [ci] ERROR line above."
fi

check_tool() { # <name> <expected-pattern> <command...>
  local name="$1" expect="$2" out path
  shift 2
  if ! path="$(command -v "$name" 2>/dev/null)"; then
    note "MISSING   $name (not on PATH; expected in $CI_TOOLS_DIR/bin)"; problems=$((problems + 1)); return
  fi
  out="$("$@" 2>&1 | head -n 3 | tr '\n' ' ' || true)"
  if grep -Eq "$expect" <<<"$out"; then
    note "OK        $name -> $path ($out)"
  else
    note "WRONG-VERSION $name -> $path reports '$out' (approved: $expect)"; problems=$((problems + 1))
  fi
}

check_tool gitleaks "^${GITLEAKS_VERSION//./\\.}( |$)" gitleaks version
check_tool trivy "Version: ${TRIVY_VERSION//./\\.}" trivy --version
check_tool pip-audit "^pip-audit ${PIP_AUDIT_VERSION//./\\.}" pip-audit --version
for cmd in npm timeout python3 git; do
  if command -v "$cmd" >/dev/null 2>&1; then note "OK        $cmd -> $(command -v "$cmd")"; else note "MISSING   $cmd"; problems=$((problems + 1)); fi
done

if ((problems == 0)); then
  mkdir -p "$TRIVY_CACHE_DIR"
  if python3 ci/scripts/security-report.py db-fresh "$TRIVY_CACHE_DIR"; then
    note "OK        Trivy databases fresh in $TRIVY_CACHE_DIR (no download needed)"
  else
    note "Refreshing Trivy databases in $TRIVY_CACHE_DIR"
    if command -v flock >/dev/null 2>&1; then exec 9>"$TRIVY_CACHE_DIR/.yall-street-ci.lock"; flock -w 300 9 || true; fi
    if python3 ci/scripts/security-report.py db-fresh "$TRIVY_CACHE_DIR"; then
      note "OK        Trivy databases were refreshed by a concurrent build"
    elif timeout 10m trivy image --quiet --cache-dir "$TRIVY_CACHE_DIR" --download-db-only 2>"$CI_STATE_DIR/trivy-db.stderr" \
        && timeout 10m trivy image --quiet --cache-dir "$TRIVY_CACHE_DIR" --download-java-db-only 2>>"$CI_STATE_DIR/trivy-db.stderr"; then
      note "OK        Trivy vulnerability databases downloaded"
    else
      python3 ci/scripts/security-report.py redact-log "$CI_STATE_DIR/trivy-db.stderr" "$CI_REPORT_DIR/security-logs/trivy-db.stderr.log" "trivy db download" || true
      note "FAILED    Trivy vulnerability database download (network/registry access to ghcr.io? see security-logs/trivy-db.stderr.log)"
      problems=$((problems + 1))
    fi
  fi
fi

((problems == 0)) || die "Security tool preflight failed ($problems problem(s)); see $report. Fix the agent before running the build."
log "Security tool preflight passed."
