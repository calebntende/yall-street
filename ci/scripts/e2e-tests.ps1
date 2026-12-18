# Optional stage (Windows): end-to-end suite. Fails loudly when none exists instead of reporting a false pass.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Set-Location (Join-Path $CI_ROOT 'client\app')
if (Test-NativeOk 'node' @('-e', 'process.exit((require("./package.json").scripts||{}).e2e ? 0 : 1)')) {
  Select-Node
  $env:CI = 'true'
  Invoke-Npm @('run', 'e2e')
  if ($LASTEXITCODE -ne 0) { Die 'End-to-end tests failed.' }
} else {
  Die "RUN_E2E_TESTS was requested, but this repository has no end-to-end suite (no 'e2e' script in client/app/package.json). Add one, or run the job with RUN_E2E_TESTS=false."
}
