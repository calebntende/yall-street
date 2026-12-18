#!/usr/bin/env bash
# Optional stage: end-to-end suite. The repository defines none today, so this fails loudly when requested
# instead of reporting a false pass. Add an `e2e` npm script to client/app/package.json to enable it.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

cd "$CI_ROOT/client/app"
if node -e 'process.exit((require("./package.json").scripts||{}).e2e ? 0 : 1)'; then
  select_node
  CI=true npm run e2e
else
  die "RUN_E2E_TESTS was requested, but this repository has no end-to-end suite (no 'e2e' script in client/app/package.json). Add one, or run the job with RUN_E2E_TESTS=false."
fi
