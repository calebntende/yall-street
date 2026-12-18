#!/usr/bin/env bash
# Stage 4: integration tests against an isolated PostgreSQL (never a developer or production database).
#   1. existing embedded-Kafka pipeline test (*PipelineTest)
#   2. Flyway: production migration set on an empty DB, then dev set via the real application startup
#   3. authentication / trading / STOMP checks against the packaged jar
#   4. SQL invariants on balances, positions and executed trades
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

select_java_21
FLYWAY_VERSION="11.7.2" # same version the Spring Boot parent manages and run-local.sh uses
MIGRATIONS="$CI_ROOT/server/src/main/resources/db/migration"

cleanup() {
  local rc=$?
  trap - EXIT
  stop_jar
  if ((rc != 0)); then
    # Diagnostics for failed runs; archived with .ci/reports by the Jenkinsfile. Secrets are never part of these logs.
    ci_compose logs --no-color --tail 200 >"$CI_REPORT_DIR/integration-compose-logs.txt" 2>&1 || true
    cp -f "$CI_STATE_DIR/server-jar.log" "$CI_REPORT_DIR/integration-server-jar.log" 2>/dev/null || true
    warn "Integration stage failed; diagnostics saved under reports/ (integration-*.txt|log)."
  fi
  ci_compose down --volumes --remove-orphans >/dev/null 2>&1 || true
  exit "$rc"
}
trap cleanup EXIT

log "Running existing integration-style backend tests (*PipelineTest, embedded Kafka)."
(cd "$CI_ROOT/server" && mvn_cmd test -DargLine=-Xmx768m -Dtest='*PipelineTest' -Dsurefire.failIfNoSpecifiedTests=false)

log "Starting isolated PostgreSQL (project $CI_PROJECT)."
retry 2 15 "PostgreSQL startup" ci_compose up -d --wait --wait-timeout 90 postgres
db_port="$(host_port_of postgres 5432)"
[[ -n "$db_port" ]] || die "Could not determine the PostgreSQL host port."

flyway() { # flyway <goal> <database> <locations>
  local goal="$1" db="$2" locations="$3"
  (cd "$CI_ROOT/server" && mvn_cmd -q "org.flywaydb:flyway-maven-plugin:$FLYWAY_VERSION:$goal" \
    -Dflyway.url="jdbc:postgresql://127.0.0.1:$db_port/$db" \
    -Dflyway.user="$CI_DB_USER" -Dflyway.password="$CI_DB_PASSWORD" \
    -Dflyway.schemas="$CI_SCHEMA" -Dflyway.defaultSchema="$CI_SCHEMA" \
    -Dflyway.locations="$locations")
}

load_ci_env
log "Flyway: applying the production migration set (no dev seed data) to an empty database."
PSQL_DB=postgres psql_ci -c "CREATE DATABASE leap_migration_only OWNER $CI_DB_USER" >/dev/null
flyway migrate leap_migration_only "filesystem:$MIGRATIONS"
flyway validate leap_migration_only "filesystem:$MIGRATIONS"
failed="$(PSQL_DB=leap_migration_only psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE NOT success")"
[[ "$failed" == "0" ]] || die "Flyway history on the clean database contains $failed failed migrations."
applied="$(PSQL_DB=leap_migration_only psql_ci -c "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE success")"
log "Production migration set applied cleanly ($applied migrations)."

log "Starting the packaged jar (dev profile, optional services OFF) against the CI database."
port="$(free_port)"
start_jar "$port" "$db_port"
base="http://127.0.0.1:$port"
wait_for_jar "$base" 90

# The app ran Flyway (migration + dev seed) and Hibernate ddl-auto=validate on startup; re-validate explicitly.
flyway validate "$CI_DB_NAME" "filesystem:$MIGRATIONS,filesystem:$CI_ROOT/server/src/main/resources/db/dev"
log "Flyway history validated for the application database."

max_trade="$(psql_ci -c "SELECT coalesce(max(id),0) FROM $CI_SCHEMA.trade_history")"
max_order="$(psql_ci -c "SELECT coalesce(max(id),0) FROM $CI_SCHEMA.order_history WHERE status='EXECUTED'")"

python3 "$CI_ROOT/ci/scripts/api_checks.py" "$base" --label integration --junit "$CI_REPORT_DIR/api-integration-junit.xml"

log "Checking ledger invariants in the database."
sql_check() { # sql_check <description> <query returning a single number that must be 0>
  local value
  value="$(psql_ci -c "$2")"
  [[ "$value" == "0" ]] || die "Invariant violated: $1 (count=$value)."
  log "OK: $1"
}
sql_check "no account has a negative cash balance" "SELECT count(*) FROM $CI_SCHEMA.accounts WHERE cash_balance < 0"
sql_check "no portfolio position has a non-positive quantity" "SELECT count(*) FROM $CI_SCHEMA.portfolio_positions WHERE quantity <= 0"
sql_check "every executed order in this run has exactly one matching trade" \
  "SELECT abs((SELECT count(*) FROM $CI_SCHEMA.order_history WHERE status='EXECUTED' AND id > $max_order)
            - (SELECT count(*) FROM $CI_SCHEMA.trade_history WHERE id > $max_trade))"
sql_check "executed order totals equal quantity x unit price" \
  "SELECT count(*) FROM $CI_SCHEMA.trade_history WHERE id > $max_trade AND abs(total_value - quantity * unit_price) > 0.0001"

log "Integration stage passed."
