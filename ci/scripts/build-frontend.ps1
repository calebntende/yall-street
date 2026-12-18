# Stage 3a (Windows): Angular install (lockfile), lint (when configured), unit tests, production build.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Select-Node
Require-Tar
Set-Location (Join-Path $CI_ROOT 'client\app')
Log "Using Node $((Get-NativeOutput 'node' @('--version')) -join ' ') / npm $((Invoke-Npm @('--version')) -join ' ')"
$env:CI = 'true'

# `npm ci` fails if package.json and package-lock.json disagree and never rewrites the lockfile.
$ok = Retry 3 10 'npm ci' { Invoke-Npm @('ci', '--no-audit', '--no-fund', '--prefer-offline'); $LASTEXITCODE -eq 0 }
if (-not $ok) { Die 'npm ci failed.' }

$hasLint = Test-NativeOk 'node' @('-e', 'const a=require("./angular.json");const p=Object.values(a.projects)[0];process.exit(p.architect&&p.architect.lint?0:1)')
if ($hasLint) {
  Log 'Running Angular lint target.'
  Invoke-Ng @('lint')
  if ($LASTEXITCODE -ne 0) { Die 'Angular lint failed.' }
} else {
  Log "No Angular 'lint' target is configured in angular.json; lint is skipped (nothing to run, not a failure)."
}

Log 'Running unit tests (non-interactive).'
$junit = Join-Path $CI_REPORT_DIR 'frontend-junit.xml'
Invoke-Ng @('test', '--no-watch', '--reporters=default', '--reporters=junit', "--output-file=$junit")
if ($LASTEXITCODE -ne 0) { Die 'Frontend unit tests failed.' }
if (-not (Test-Path $junit) -or (Get-Item $junit).Length -eq 0) { Die 'Frontend tests ran but produced no JUnit report.' }

Log 'Building production bundle.'
Invoke-Ng @('build', '--configuration', 'production')
if ($LASTEXITCODE -ne 0) { Die 'Angular production build failed.' }

if (-not (Test-Path 'dist\leap-client\browser\index.html')) { Die 'Production build did not produce dist\leap-client\browser\index.html.' }
$tgz = Join-Path $CI_STATE_DIR 'frontend-dist.tgz'
Invoke-Native 'Packaging the frontend bundle' 'tar' @('-C', 'dist\leap-client', '-czf', $tgz, 'browser')
Log 'Frontend build complete.'
