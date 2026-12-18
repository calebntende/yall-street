# Stage 3c (Windows): Python Insights (FastAPI) tests and startup check in an isolated virtualenv.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Set-Location (Join-Path $CI_ROOT 'insights')
$venv = Join-Path $CI_STATE_DIR 'venv-insights'
Invoke-Python @('-m', 'venv', $venv)
if ($LASTEXITCODE -ne 0) { Die 'Creating the Python virtualenv failed.' }
$py = Join-Path $venv 'Scripts\python.exe'
$ok = Retry 3 10 'pip install' { & $py -m pip install --disable-pip-version-check --quiet -r requirements-dev.txt; $LASTEXITCODE -eq 0 }
if (-not $ok) { Die 'pip install failed.' }

Log 'Running pytest.'
& $py -m pytest -q "--junitxml=$(Join-Path $CI_REPORT_DIR 'insights-junit.xml')"
if ($LASTEXITCODE -ne 0) { Die 'Insights tests failed.' }

Log 'Validating service startup.'
$port = Get-FreePort
$env:INSIGHTS_HOST = '127.0.0.1'; $env:INSIGHTS_PORT = "$port"
$out = Join-Path $CI_STATE_DIR 'insights-startup.log'
$proc = Start-Process -FilePath $py -ArgumentList @('-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', "$port") `
          -WorkingDirectory (Get-Location).Path -RedirectStandardOutput $out -RedirectStandardError "$out.err" -WindowStyle Hidden -PassThru
try {
  for ($n = 1; $n -le 20; $n++) {
    if (Test-HttpOk "http://127.0.0.1:$port/ready" 2) { Log 'Insights service answered /ready.'; return }
    if ($proc.HasExited) { Show-LogTail $out 80; Die 'Insights exited during startup.' }
    Start-Sleep -Seconds 1
  }
  Show-LogTail $out 80
  Die 'Insights did not answer /ready in time.'
} finally {
  Stop-ProcessTree $proc.Id
}
