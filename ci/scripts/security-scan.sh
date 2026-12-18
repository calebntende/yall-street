#!/usr/bin/env bash
# Stage 6: committed-secret detection and dependency vulnerability scanning.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
source "$(dirname "${BASH_SOURCE[0]}")/security-tools.env"

cd "$CI_ROOT"
logs_dir="$CI_REPORT_DIR/security-logs"
mkdir -p "$logs_dir"
summary="$CI_REPORT_DIR/security-summary.txt"
secret_raw="$CI_STATE_DIR/secret-scan.raw.json"
npm_raw="$CI_STATE_DIR/npm-audit.raw.json"
pip_raw="$CI_STATE_DIR/pip-audit.raw.json"
java_raw="$CI_STATE_DIR/java-dependency-audit.raw.json"
diagnostic="$CI_STATE_DIR/security-scanner.stderr"
java_pom_raw="$CI_STATE_DIR/trivy-pom.raw.json"
java_jar_raw="$CI_STATE_DIR/trivy-jar.raw.json"
trap 'rm -f "$secret_raw" "$npm_raw" "$pip_raw" "$java_raw" "$java_pom_raw" "$java_jar_raw" "$diagnostic"' EXIT
rm -f "$secret_raw" "$npm_raw" "$pip_raw" "$java_raw" "$java_pom_raw" "$java_jar_raw" "$diagnostic" "$logs_dir"/*.stderr.log

# Keep a redacted copy of the scanner's stderr for troubleshooting (archived with the reports).
save_log() { python3 ci/scripts/security-report.py redact-log "$diagnostic" "$logs_dir/$1.stderr.log" "$2" || true; }

secret_status=missing
secret_version=unavailable
npm_status=missing
npm_version=unavailable
pip_status=missing
pip_version=unavailable
java_status=missing
java_version=unavailable
java_db_status=unavailable
secret_failure_reason=none
npm_failure_reason=none
pip_failure_reason=scanner-missing
java_failure_reason=scanner-missing

version_line() {
  local output
  output="$("$@" 2>/dev/null | head -n 1)" || return 1
  printf '%s' "$output" | tr -cd '[:print:]' | cut -c1-80
}

### 1. Secrets ################################################################################
printf '%s\n' '== Secret scan =='
if command -v gitleaks >/dev/null 2>&1; then
  secret_version="$(version_line gitleaks version || echo unknown)"
  rm -f "$secret_raw"
  gitleaks_exit=0
  timeout 3m gitleaks detect --source . --no-banner --redact --no-git \
    --report-format json --report-path "$secret_raw" >/dev/null 2>"$diagnostic" || gitleaks_exit=$?
  save_log gitleaks "gitleaks exit=$gitleaks_exit"
  if ((gitleaks_exit == 0)); then
    secret_status=passed
  elif ((gitleaks_exit == 1)) && python3 ci/scripts/security-report.py validate secret "$secret_raw" >/dev/null 2>&1; then
    # Gitleaks uses exit code 1 for findings. Other failures remain operational gaps.
    secret_status=passed
  else
    secret_status=failed
    if ((gitleaks_exit == 124 || gitleaks_exit == 137)); then
      secret_failure_reason=scanner-timeout
    else
      secret_failure_reason=scanner-execution-failed
    fi
  fi
else
  secret_status=fallback
  secret_version=builtin-patterns-v1
  secret_failure_reason=scanner-missing
  printf '%s\n' 'gitleaks unavailable; running the built-in pattern scan (reduced coverage).'
  tracked_env="$(git ls-files | grep -E '(^|/)\.env(\..+)?$' | grep -v -E '\.env\.(example|sample|template)$' || true)"
  hits=()
  if [[ -n "$tracked_env" ]]; then
    while IFS= read -r file; do
      [[ -n "$file" ]] && hits+=("{\"file\":\"$(printf '%s' "$file" | python3 -c 'import json,sys; print(json.dumps(sys.stdin.read())[1:-1])')\",\"rule_id\":\"tracked-env\"}")
    done <<<"$tracked_env"
  fi
  mapfile -t files < <(git ls-files | grep -v -E '^\.venv/|package-lock\.json$|\.(svg|png|jpg|jpeg|ico|woff2?|jar)$')
  patterns=(
    'AKIA[0-9A-Z]{16}'
    '-----BEGIN ([A-Z]+ )?PRIVATE KEY-----'
    'gh[pousr]_[A-Za-z0-9]{36,}'
    'github_pat_[A-Za-z0-9_]{40,}'
    'xox[baprs]-[A-Za-z0-9-]{10,}'
    'AIza[0-9A-Za-z_-]{35}'
    'sk_live_[0-9A-Za-z]{20,}'
    # Only quoted values are treated as secrets; unquoted object or method expressions are not credentials.
    '(api[_-]?key|secret|passw(or)?d|token)[A-Za-z_]*["'\'']?[[:space:]]*[:=][[:space:]]*["'\''][A-Za-z0-9/+_.-]{24,}["'\'']'
  )
  allow='local-only-change-me|dev-only-secret|\$\{|ci-placeholder|ci-validate-only|process\.env|os\.environ|os\.getenv|password123'
  for index in "${!patterns[@]}"; do
    while IFS= read -r hit; do
      [[ -z "$hit" ]] && continue
      location="${hit%%:*}"
      content="${hit#*:}"; content="${content#*:}"
      grep -E -q "$allow" <<<"$content" && continue
      encoded_file="$(printf '%s' "$location" | python3 -c 'import json,sys; print(json.dumps(sys.stdin.read())[1:-1])')"
      hits+=("{\"file\":\"$encoded_file\",\"rule_id\":\"pattern-$index\"}")
    done < <(grep -E -n -H -I -e "${patterns[$index]}" "${files[@]}" 2>/dev/null || true)
  done
  printf '[%s]\n' "$(IFS=,; echo "${hits[*]:-}")" >"$secret_raw"
  printf 'built-in pattern scan: %s findings across %s tracked files\n' "${#hits[@]}" "${#files[@]}"
fi
if git ls-files | grep -q '^\.venv/'; then
  printf '%s\n' 'WARNING: a Python virtualenv (.venv/) is committed to git and is excluded from secret scanning.'
fi

### 2. Angular dependencies ###################################################################
printf '\n%s\n' '== Dependency scan =='
if command -v npm >/dev/null 2>&1 && command -v timeout >/dev/null 2>&1; then
  npm_version="$(version_line npm --version || echo unknown)"
  for attempt in 1 2 3; do
    rm -f "$npm_raw"
    npm_exit=0
    (cd client/app && timeout 1m npm audit --omit=dev --json >"$npm_raw" 2>/dev/null) || npm_exit=$?
    npm_status=failed
    if python3 ci/scripts/security-report.py validate npm "$npm_raw" >/dev/null 2>&1; then
      npm_status=passed
      npm_failure_reason=none
      break
    fi
    if ((npm_exit == 124)); then
      npm_failure_reason=scanner-timeout
    elif grep -Eqi '429|rate.?limit|too many requests' "$npm_raw" 2>/dev/null; then
      npm_failure_reason=registry-rate-limited
    elif grep -Eqi 'ECONN|ENOTFOUND|EAI_AGAIN|ETIMEDOUT|registry|E401|E403' "$npm_raw" 2>/dev/null; then
      npm_failure_reason=registry-or-network-unavailable
    else
      npm_failure_reason=invalid-report
    fi
    printf 'npm audit could not produce a valid report (attempt %s/3): %s\n' "$attempt" "$npm_failure_reason"
    ((attempt == 3)) || sleep 5
  done
else
  printf '%s\n' 'npm audit unavailable (npm or timeout is not installed).'
  npm_failure_reason=scanner-missing
fi

### 3. Python Insights dependencies ############################################################
# pip-audit runs from its own virtual environment (install-security-tools.sh) and resolves the production
# requirements, including transitive dependencies, in a throw-away environment of its own.
if ! command -v pip-audit >/dev/null 2>&1; then
  pip_status=missing
  pip_failure_reason=scanner-missing
  printf '%s\n' 'pip-audit is not installed; run ci/scripts/install-security-tools.sh. Python coverage is incomplete.'
elif ! command -v timeout >/dev/null 2>&1; then
  pip_status=missing
  pip_failure_reason=scanner-missing
else
  pip_version="$(version_line pip-audit --version || echo unknown)"
  rm -f "$pip_raw"
  pip_exit=0
  timeout 5m pip-audit -r insights/requirements.txt --format json --progress-spinner off \
    >"$pip_raw" 2>"$diagnostic" || pip_exit=$?
  save_log pip-audit "pip-audit exit=$pip_exit"
  # Exit 0 = clean, 1 = vulnerabilities found (report still valid); anything else is an execution failure.
  if ((pip_exit == 124 || pip_exit == 137)); then
    pip_status=failed; pip_failure_reason=scanner-timeout
  elif ((pip_exit > 1)); then
    pip_status=failed; pip_failure_reason=scanner-execution-failed
  elif python3 ci/scripts/security-report.py validate pip "$pip_raw" >/dev/null 2>&1; then
    pip_status=passed; pip_failure_reason=none
  else
    pip_status=failed
    if grep -Eqi '429|rate.?limit|too many requests' "$diagnostic" 2>/dev/null; then
      pip_failure_reason=package-index-rate-limited
    elif grep -Eqi 'network|connection|certificate|proxy|index-url|could not find a version|name resolution' "$diagnostic" 2>/dev/null; then
      pip_failure_reason=package-index-or-network-unavailable
    else
      pip_failure_reason=invalid-report
    fi
  fi
  [[ "$pip_status" == passed ]] || printf 'pip-audit did not produce a valid report (%s); Python coverage is incomplete.\n' "$pip_failure_reason"
fi

### 4. Java resolved and packaged dependencies #################################################
if ! command -v trivy >/dev/null 2>&1 || ! command -v timeout >/dev/null 2>&1; then
  printf '%s\n' 'Trivy is not installed; Java Maven dependencies were not scanned. Run ci/scripts/install-security-tools.sh.'
  java_failure_reason=scanner-missing
else
  java_version="$(version_line trivy --version || echo unknown)"
  trivy_cache="$TRIVY_CACHE_DIR"
  mkdir -p "$trivy_cache"
  # Serialize cache access between builds; the vulnerability DBs are downloaded only when stale or absent.
  if command -v flock >/dev/null 2>&1; then
    { exec 9>"$trivy_cache/.yall-street-ci.lock"; } 2>/dev/null && flock -w 120 9 || warn "Could not lock the Trivy cache; continuing without a lock."
  fi
  db_args=()
  if python3 ci/scripts/security-report.py db-fresh "$trivy_cache"; then
    db_args=(--skip-db-update --skip-java-db-update)
    cache_mode='cached databases'
  else
    cache_mode='databases refreshed'
  fi
  if [[ ! -f server/pom.xml || ! -f server/target/team-skeleton.jar ]]; then
    java_status=failed
    java_failure_reason=packaged-jar-missing
  else
    java_failure_reason=scanner-failed-or-database-unavailable
    for attempt in 1 2; do
      rm -f "$java_pom_raw" "$java_jar_raw" "$java_raw"
      trivy_exit=0
      : >"$diagnostic"
      # 1) resolved Maven dependency tree (pom.xml), 2) the packaged Spring Boot JAR incl. nested BOOT-INF/lib jars.
      timeout 5m trivy fs --quiet --cache-dir "$trivy_cache" "${db_args[@]}" --scanners vuln --format json \
        --output "$java_pom_raw" --exit-code 0 --timeout 4m server/pom.xml >/dev/null 2>>"$diagnostic" || trivy_exit=$?
      if ((trivy_exit == 0)); then
        timeout 5m trivy rootfs --quiet --cache-dir "$trivy_cache" "${db_args[@]}" --scanners vuln --format json \
          --output "$java_jar_raw" --exit-code 0 --timeout 4m server/target/team-skeleton.jar >/dev/null 2>>"$diagnostic" || trivy_exit=$?
      fi
      save_log trivy "trivy attempt=$attempt exit=$trivy_exit"
      if ((trivy_exit == 0)); then
        java_db_status=available
        if python3 ci/scripts/security-report.py merge-trivy "$java_raw" "$java_pom_raw" "$java_jar_raw" \
            && python3 ci/scripts/security-report.py validate trivy "$java_raw" >/dev/null 2>&1; then
          java_status=passed
          java_failure_reason=none
        else
          java_status=failed
          java_failure_reason=invalid-report
        fi
        break
      fi
      java_status=failed
      if grep -Eqi 'database.*(invalid|corrupt|malformed)|invalid.*database|checksum.*(fail|invalid)' "$diagnostic"; then
        java_db_status=invalid
        java_failure_reason=invalid-vulnerability-database
        rm -rf -- "$trivy_cache/db" "$trivy_cache/java-db"   # force a clean download on the retry
        db_args=()
      elif ((trivy_exit == 124 || trivy_exit == 137)) || grep -Eqi 'timed out|timeout|deadline' "$diagnostic"; then
        java_failure_reason=scanner-or-database-timeout
      elif grep -Eqi '429|rate.?limit|too many requests|toomanyrequests' "$diagnostic"; then
        java_failure_reason=vulnerability-database-rate-limited
      elif grep -Eqi 'network|connection|certificate|proxy|failed to download|dial tcp|no such host' "$diagnostic"; then
        java_failure_reason=vulnerability-database-or-network-unavailable
      else
        java_db_status=unavailable
        java_failure_reason=scanner-execution-failed
      fi
      ((attempt == 2)) || sleep 5
    done
  fi
  if [[ "$java_status" == passed ]]; then
    printf 'Trivy scanned server/pom.xml and server/target/team-skeleton.jar; vulnerability database available (%s).\n' "$cache_mode"
  else
    printf 'Trivy scan failed (%s); Java coverage is incomplete.\n' "$java_failure_reason"
  fi
fi

### Publish redacted, machine-readable reports ################################################
mkdir -p "$CI_REPORT_DIR"
python3 ci/scripts/security-report.py finalize \
  --summary "$summary" \
  --secret-report "$secret_raw" --secret-status "$secret_status" --secret-version "$secret_version" \
  --secret-failure-reason "$secret_failure_reason" \
  --npm-report "$npm_raw" --npm-status "$npm_status" --npm-version "$npm_version" \
  --npm-failure-reason "$npm_failure_reason" \
  --pip-report "$pip_raw" --pip-status "$pip_status" --pip-version "$pip_version" \
  --pip-failure-reason "$pip_failure_reason" \
  --java-report "$java_raw" --java-status "$java_status" --java-version "$java_version" --java-db-status "$java_db_status" \
  --java-failure-reason "$java_failure_reason" \
  --report-dir "$CI_REPORT_DIR"
