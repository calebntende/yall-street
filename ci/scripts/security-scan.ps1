# Stage 6 (Windows): committed-secret detection and dependency vulnerability scanning. Counterpart of security-scan.sh.
# Findings print file:line only, never the matched value. Scanners that are not installed are reported as SKIPPED in
# the summary (never silently); installed scanners fail the stage on findings.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Set-Location $CI_ROOT
$summary = Join-Path $CI_REPORT_DIR 'security-summary.txt'
'' | Set-Content -Path $summary
$script:status = 0
function Note([string]$m) { Write-Host $m; Add-Content -Path $summary -Value $m }

### 1. Secrets ################################################################################
Note '== Secret scan =='
$tracked = @(Get-NativeOutput 'git' @('ls-files') | Where-Object { $_ })
if (Test-Cmd gitleaks) {
  if (Test-NativeOk 'gitleaks' @('detect', '--source', '.', '--no-banner', '--redact', '--no-git')) { Note 'gitleaks: no findings' }
  else { Note "gitleaks: FINDINGS (run 'gitleaks detect --redact --no-git' locally; values are not printed here)"; $script:status = 1 }
} else {
  Note 'gitleaks not installed; using the built-in pattern scan.'
  $trackedEnv = @($tracked | Where-Object { $_ -match '(^|/)\.env(\..+)?$' -and $_ -notmatch '\.env\.(example|sample|template)$' })
  if ($trackedEnv.Count) { Note "FINDING: environment file(s) are tracked by git: $($trackedEnv -join ' ')"; $script:status = 1 }

  # Binary/vendored paths are skipped. NOTE: a committed .venv/ is reported separately below.
  $files = @($tracked | Where-Object { $_ -notmatch '^\.venv/' -and $_ -notmatch 'package-lock\.json$' -and $_ -notmatch '\.(svg|png|jpg|jpeg|ico|woff2?|jar|pyc)$' })
  $patterns = @(
    'AKIA[0-9A-Z]{16}',
    '-----BEGIN ([A-Z]+ )?PRIVATE KEY-----',
    'gh[pousr]_[A-Za-z0-9]{36,}',
    'github_pat_[A-Za-z0-9_]{40,}',
    'xox[baprs]-[A-Za-z0-9-]{10,}',
    'AIza[0-9A-Za-z_-]{35}',
    'sk_live_[0-9A-Za-z]{20,}',
    '(api[_-]?key|secret|passw(or)?d|token)[A-Za-z_]*["'']?\s*[:=]\s*["'']?[A-Za-z0-9/+_.-]{24,}'
  )
  # Documented local-only placeholders and variable references are not secrets.
  $allow = 'local-only-change-me|dev-only-secret|\$\{|ci-placeholder|ci-validate-only|process\.env|os\.environ|os\.getenv|password123'
  $hits = 0
  foreach ($pattern in $patterns) {
    foreach ($m in (Select-String -Path $files -Pattern $pattern -CaseSensitive -ErrorAction SilentlyContinue)) {
      if ($m.Line -match $allow) { continue }
      Note "FINDING: possible secret at $($m.Path):$($m.LineNumber) (pattern class $($pattern.Substring(0, [Math]::Min(18, $pattern.Length)))...)"
      $hits++
    }
  }
  if ($hits -gt 0) { $script:status = 1 } else { Note "built-in scan: no findings in $($files.Count) tracked files" }
}
if ($tracked | Where-Object { $_ -match '^\.venv/' } | Select-Object -First 1) {
  Note 'WARNING: a Python virtualenv (.venv/) is committed to git. It is not scanned and should be removed from version control (see docs/jenkins-ci-cd.md).'
}

### 2. Dependencies ###########################################################################
Note ''
Note '== Dependency scan =='
if (Test-Cmd npm) {
  $auditJson = Join-Path $CI_STATE_DIR 'npm-audit.json'
  $auditOk = $false
  for ($attempt = 1; $attempt -le 3 -and -not $auditOk; $attempt++) {
    Push-Location (Join-Path $CI_ROOT 'client\app')
    try { Get-NativeOutput 'npm' @('audit', '--omit=dev', '--json') | Set-Content -Path $auditJson -Encoding utf8 } finally { Pop-Location }
    try { $audit = Get-Content $auditJson -Raw | ConvertFrom-Json; if (-not $audit.error -and $audit.metadata) { $auditOk = $true } } catch { }
    if (-not $auditOk) { Warn "npm audit registry call failed (attempt $attempt/3)."; Start-Sleep -Seconds 5 }
  }
  if ($auditOk) {
    $v = $audit.metadata.vulnerabilities
    Note "npm audit (production deps): critical=$($v.critical) high=$($v.high) moderate=$($v.moderate) low=$($v.low)"
    if (($v.critical + $v.high) -gt 0) { Note "FINDING: npm production dependencies have high/critical advisories (see $auditJson)."; $script:status = 1 }
  } else {
    Note 'FINDING: npm audit could not reach the registry; dependency scan is incomplete.'
    $script:status = 1
  }
} else {
  Note 'SKIPPED: npm not available.'
}

if (Test-Cmd pip-audit) {
  $pipOut = Join-Path $CI_STATE_DIR 'pip-audit.txt'
  Get-NativeOutput 'pip-audit' @('-r', 'insights\requirements.txt', '--progress-spinner', 'off') | Set-Content -Path $pipOut
  if ($LASTEXITCODE -eq 0) { Note 'pip-audit: no known vulnerabilities in insights/requirements.txt' }
  else { Note 'FINDING: pip-audit reported problems (see pip-audit.txt in the archived reports).'; $script:status = 1 }
} else {
  Note 'SKIPPED: pip-audit is not installed on this agent (Python dependencies not scanned).'
}

if (Test-Cmd trivy) {
  $trivyOut = Join-Path $CI_STATE_DIR 'trivy-maven.txt'
  Get-NativeOutput 'trivy' @('fs', '--quiet', '--scanners', 'vuln', '--severity', 'HIGH,CRITICAL', '--exit-code', '1', 'server\pom.xml') | Set-Content -Path $trivyOut
  if ($LASTEXITCODE -eq 0) { Note 'trivy: no HIGH/CRITICAL findings in server/pom.xml' }
  else { Note 'FINDING: trivy reported HIGH/CRITICAL Maven dependency issues (see trivy-maven.txt).'; $script:status = 1 }
} else {
  Note 'SKIPPED: no approved Java dependency scanner (trivy / OWASP dependency-check) is installed; Maven dependencies not scanned.'
}

foreach ($f in 'npm-audit.json', 'pip-audit.txt', 'trivy-maven.txt') {
  $p = Join-Path $CI_STATE_DIR $f
  if (Test-Path $p) { Copy-Item $p $CI_REPORT_DIR -Force }
}
if ($script:status -ne 0) { Die "Security validation failed; see $summary." }
Log 'Security validation passed.'
