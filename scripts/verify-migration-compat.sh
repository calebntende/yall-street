#!/usr/bin/env bash
# Proves that a candidate release can be migrated onto what production currently has AND that every backend that may run
# against the migrated schema (currently deployed, pinned failsafe, candidate) still works. Uses a THROWAWAY local PostgreSQL
# only; it never receives production credentials and refuses non-local hosts.
#   1. builds the schema production has now: migrations of DEPLOYED_SHA applied to an empty database,
#   2. applies the candidate's migrations (Flyway validates checksums, so edited/removed migrations fail),
#   3. boots each distinct backend jar (deployed, failsafe, candidate) against the migrated schema with Hibernate
#      ddl-auto=validate and Flyway validation ON, requires /actuator/health UP and a DB-backed API call to succeed.
# Env: CANDIDATE_SHA DEPLOYED_SHA FAILSAFE_SHA (full SHAs, all in this checkout); PROD_SPRING_PROFILES (profiles production
#      runs with; "dev" adds db/dev seed migrations as in production); PGHOST PGPORT PGDATABASE PGUSER PGPASSWORD;
#      JAR (candidate jar, default server/target/team-skeleton.jar); FLYWAY_IMAGE (default flyway/flyway:11)
set -Eeuo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
MIG_DIR="server/src/main/resources/db/migration"
DEV_DIR="server/src/main/resources/db/dev"
JAR="${JAR:-server/target/team-skeleton.jar}"
FLYWAY_IMAGE="${FLYWAY_IMAGE:-flyway/flyway:11}"
PGHOST="${PGHOST:-127.0.0.1}" PGPORT="${PGPORT:-5432}" PGDATABASE="${PGDATABASE:-compat}"
PGUSER="${PGUSER:-postgres}" PGPASSWORD="${PGPASSWORD:?PGPASSWORD is required}"
PROFILES="${PROD_SPRING_PROFILES:-}"
SCHEMA=leap_247
log() { echo "[migration-compat] $*"; }
die() { echo "[migration-compat] ERROR: $*" >&2; exit 1; }

for v in CANDIDATE_SHA DEPLOYED_SHA FAILSAFE_SHA; do
  [[ "${!v:-}" =~ ^[0-9a-f]{40}$ ]] || die "$v must be a full 40-character SHA."
done
case "$PGHOST" in 127.0.0.1|localhost) ;; *) die "Refusing to run against non-local database host '$PGHOST'." ;; esac
test -s "$JAR" || die "Candidate jar $JAR not found."
if [[ ",${PROFILES// /}," == *",dev,"* ]]; then WITH_DEV=true; else WITH_DEV=false; fi

work="$(mktemp -d)"; app_pid=""
cleanup() {
  [[ -n "$app_pid" ]] && kill "$app_pid" 2>/dev/null || true
  git worktree prune 2>/dev/null || true
  rm -rf "$work"
}
trap cleanup EXIT

# extract_migrations <sha> <dir>: the exact migration set that release shipped (db/migration + db/dev when production runs dev).
extract_migrations() {
  local sha="$1" dir="$2" p
  local paths=("$MIG_DIR"); $WITH_DEV && paths+=("$DEV_DIR")
  mkdir -p "$dir"
  for p in "${paths[@]}"; do
    git cat-file -e "$sha:$p" 2>/dev/null || continue
    git archive "$sha" "$p" | tar -x -C "$dir" --strip-components=6
  done
}

flyway() { # flyway <dir> <command>
  docker run --rm --network host -v "$1:/flyway/sql:ro" "$FLYWAY_IMAGE" \
    -url="jdbc:postgresql://$PGHOST:$PGPORT/$PGDATABASE" -user="$PGUSER" -password="$PGPASSWORD" \
    -schemas="$SCHEMA" -defaultSchema="$SCHEMA" -createSchemas=true -locations=filesystem:/flyway/sql \
    -cleanDisabled=true "${@:2}"
}

# jar_for <sha> -> path of a backend jar built from that commit (the candidate jar is reused).
jar_for() {
  if [[ "$1" == "$CANDIDATE_SHA" ]]; then echo "$JAR"; return; fi
  local dir="$work/wt-${1:0:12}"
  git worktree add --detach --quiet "$dir" "$1" >&2
  (cd "$dir/server" && mvn -B -ntp -q package -DskipTests >&2)
  echo "$dir/server/target/team-skeleton.jar"
}

port=18083
boot_and_probe() { # boot_and_probe <label> <jar>
  local label="$1" jar="$2" log_file="$work/app-$1.log" i
  test -s "$jar" || die "Jar for $label was not built."
  log "Booting the $label backend against the migrated schema (ddl-auto=validate, Flyway validation on)."
  (
    export DB_URL="jdbc:postgresql://$PGHOST:$PGPORT/$PGDATABASE?currentSchema=$SCHEMA" DB_USERNAME="$PGUSER" DB_PASSWORD="$PGPASSWORD"
    export JWT_SECRET="compat-check-only-$(date +%s)-0123456789abcdef" APP_KAFKA_ENABLED=false SERVER_PORT="$port"
    export SPRING_PROFILES_ACTIVE="$PROFILES"
    exec java -jar "$jar" --spring.flyway.validate-on-migrate=true
  ) >"$log_file" 2>&1 &
  app_pid=$!
  for i in $(seq 1 90); do
    kill -0 "$app_pid" 2>/dev/null || { tail -n 60 "$log_file"; die "The $label backend exited during startup against the migrated schema."; }
    curl -fsS "http://127.0.0.1:$port/actuator/health" 2>/dev/null | grep -q '"status":"UP"' && break
    [[ $i -lt 90 ]] || { tail -n 60 "$log_file"; die "The $label backend did not become healthy within 180s."; }
    sleep 2
  done
  # DB-backed API call: the seeded admin row read through the application (only seeded when production runs dev).
  if $WITH_DEV; then
    curl -fsS "http://127.0.0.1:$port/yall/hello/admin" >/dev/null \
      || { tail -n 60 "$log_file"; die "The $label backend failed a database-backed request."; }
  fi
  kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; app_pid=""
  log "The $label backend is compatible with the migrated schema."
}

extract_migrations "$DEPLOYED_SHA" "$work/deployed"
extract_migrations "$CANDIDATE_SHA" "$work/candidate"

log "1/3 Recreating the currently deployed schema from ${DEPLOYED_SHA:0:12}'s migrations."
flyway "$work/deployed" migrate
log "2/3 Applying the candidate ${CANDIDATE_SHA:0:12} migrations to it."
flyway "$work/candidate" migrate
flyway "$work/candidate" validate

log "3/3 Verifying every backend that may run against the migrated schema."
declare -A verified=()
for entry in "deployed:$DEPLOYED_SHA" "failsafe:$FAILSAFE_SHA" "candidate:$CANDIDATE_SHA"; do
  label="${entry%%:*}" sha="${entry#*:}"
  if [[ -n "${verified[$sha]:-}" ]]; then log "The $label backend is ${sha:0:12}, already verified as ${verified[$sha]}."; continue; fi
  verified[$sha]="$label"
  boot_and_probe "$label" "$(jar_for "$sha")"
done
log "OK: the deployed, failsafe and candidate backends all operate on the migrated schema."
