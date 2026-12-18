#!/usr/bin/env bash
# Stage 3a: Angular install (lockfile), lint (when configured), unit tests, production build.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

select_node
cd "$CI_ROOT/client/app"
log "Using Node $(node --version) / npm $(npm --version)"

# `npm ci` fails if package.json and package-lock.json disagree and never rewrites the lockfile.
# Skipped when node_modules was already installed from the identical lockfile (persistent workspace); the npm
# download cache (~/.npm) still serves --prefer-offline installs when it does run.
lock_stamp="node_modules/.ci-lock.sha256"
lock_hash="$(sha256sum package-lock.json | cut -d' ' -f1)-node$(node --version)"
if [[ -d node_modules && -f "$lock_stamp" && "$(cat "$lock_stamp")" == "$lock_hash" ]]; then
  log "node_modules is up to date for this lockfile; skipping npm ci."
else
  retry 3 10 "npm ci" npm ci --no-audit --no-fund --prefer-offline
  printf '%s' "$lock_hash" > "$lock_stamp"
fi

# CI=true disables Angular's on-disk build cache by default; opt back in (.angular/cache persists in the workspace).
export NG_PERSISTENT_BUILD_CACHE=1

if node -e 'const a=require("./angular.json");const p=Object.values(a.projects)[0];process.exit(p.architect&&p.architect.lint?0:1)'; then
  log "Running Angular lint target."
  ./node_modules/.bin/ng lint
else
  log "No Angular 'lint' target is configured in angular.json; lint is skipped (nothing to run, not a failure)."
fi

log "Running unit tests (non-interactive)."
# CI=true keeps the Angular CLI non-interactive; --no-watch runs once and exits.
CI=true ./node_modules/.bin/ng test --no-watch --reporters=default --reporters=junit \
  --output-file="$CI_REPORT_DIR/frontend-junit.xml" \
  || { echo "[ci] Frontend unit tests failed." >&2; exit 1; }

[[ -s "$CI_REPORT_DIR/frontend-junit.xml" ]] || die "Frontend tests ran but produced no JUnit report."
log "Building production bundle."
CI=true ./node_modules/.bin/ng build --configuration production

[[ -f dist/leap-client/browser/index.html ]] || die "Production build did not produce dist/leap-client/browser/index.html."
tar -C dist/leap-client -czf "$CI_STATE_DIR/frontend-dist.tgz" browser
log "Frontend build complete."
