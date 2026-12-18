# Stage 8 (Windows): start the packaged images in an isolated Compose project and verify them. Counterpart of smoke-test.sh.
# Needs Docker (exit 3 when unavailable).
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Set-Location $CI_ROOT
if (-not $env:IMAGE_TAG) { Die 'IMAGE_TAG must be set' }
Require-DockerOrExit 'The smoke test'
$python = Get-PythonCommand
if (-not $python) { Die 'Python >= 3.9 is required to run api_checks.py and serve the frontend.' }
Require-Tar
Load-CiEnv
$env:SERVER_IMAGE = Get-ServerImage; $env:INSIGHTS_IMAGE = Get-InsightsImage
if (-not (Test-NativeOk 'docker' @('image', 'inspect', $env:SERVER_IMAGE))) { Die "Image $($env:SERVER_IMAGE) not found; the Docker packaging stage must run first." }

$py = $python[0]; $pyExtra = @($python | Select-Object -Skip 1)
$profiles = @('--profile', 'app')
$env:APP_KAFKA_ENABLED = 'false'; $env:WS_RELAY_ENABLED = 'false'; $env:PYTHON_INTELLIGENCE_ENABLED = 'false'
$infra = @('postgres')
if (Test-Flag ENABLE_KAFKA) { $env:CI_KAFKA_PORT = "$(Get-FreePort)"; $env:APP_KAFKA_ENABLED = 'true'; $profiles += @('--profile', 'kafka'); $infra += 'kafka' }
if (Test-Flag ENABLE_RABBITMQ) { $env:WS_RELAY_ENABLED = 'true'; $profiles += @('--profile', 'relay'); $infra += 'rabbitmq' }
if (Test-Flag ENABLE_ADVANCED_INSIGHTS) { $env:PYTHON_INTELLIGENCE_ENABLED = 'true'; $profiles += @('--profile', 'insights'); $infra += 'insights' }

function Assert-Sql([string]$What, [string]$Sql, [string]$Expected) {
  $v = Invoke-PsqlCi $Sql
  if ($v -ne $Expected) { Die "$What (got '$v', expected '$Expected')." }
}

$frontendProc = $null
$succeeded = $false
try {
  Log "Smoke stack: $($infra -join ' ') + server (Kafka=$($env:APP_KAFKA_ENABLED), RabbitMQ relay=$($env:WS_RELAY_ENABLED), Insights=$($env:PYTHON_INTELLIGENCE_ENABLED))"
  if (-not (Retry 2 20 'infrastructure startup' { Invoke-Compose ($profiles + @('up', '-d', '--wait', '--wait-timeout', '180') + $infra); $LASTEXITCODE -eq 0 })) { Die 'Infrastructure did not start.' }
  if (-not (Retry 2 20 'server startup' { Invoke-Compose ($profiles + @('up', '-d', '--wait', '--wait-timeout', '240', 'server')); $LASTEXITCODE -eq 0 })) { Die 'Server container did not start.' }

  $serverPort = Get-HostPortOf 'server' '8083'
  if (-not $serverPort) { Die 'Server port 8083 is not published.' }
  $base = "http://127.0.0.1:$serverPort"

  Log 'Backend health and startup.'
  Wait-For 'backend health endpoint' 30 2 { Test-HealthUp $base }
  if (-not (Test-HttpOk "$base/yall/hello/alice" 5)) { Die 'Public endpoint /yall/hello/alice did not respond.' }

  Log 'PostgreSQL connectivity and migrations.'
  Invoke-PsqlCi 'SELECT 1' | Out-Null
  $expected = @(Get-ChildItem 'server\src\main\resources\db\migration', 'server\src\main\resources\db\dev' -Filter 'V*.sql' -Recurse).Count
  $applied = Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE success AND type <> 'SCHEMA'"
  $failed = Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE NOT success"
  if ($failed -ne '0' -or $applied -ne "$expected") { Die "Flyway history mismatch: applied=$applied expected=$expected failed=$failed." }
  Log "Flyway: $applied/$expected migrations applied, none failed."

  Log 'Frontend availability (production bundle served as static files).'
  $dist = Join-Path $CI_STATE_DIR 'frontend-dist.tgz'
  if (-not (Test-Path $dist)) { Die 'Frontend bundle missing; the Angular build stage must run first.' }
  $serveDir = Join-Path $CI_STATE_DIR 'frontend-serve'
  if (Test-Path $serveDir) { Remove-Item $serveDir -Recurse -Force }
  New-Item -ItemType Directory -Force -Path $serveDir | Out-Null
  Invoke-Native 'Extracting the frontend bundle' 'tar' @('-xzf', $dist, '-C', $serveDir)
  $fePort = Get-FreePort
  $frontendProc = Start-Process -FilePath $py -ArgumentList ($pyExtra + @('-m', 'http.server', "$fePort", '--bind', '127.0.0.1')) `
    -WorkingDirectory (Join-Path $serveDir 'browser') -WindowStyle Hidden -PassThru
  Wait-For 'frontend static server' 15 1 { Test-HttpOk "http://127.0.0.1:$fePort/index.html" 2 }
  $index = Get-HttpText "http://127.0.0.1:$fePort/index.html"
  if ($index -notmatch '<app-root') { Die 'Frontend index.html does not contain <app-root>.' }
  if ($index -notmatch '(main-[A-Za-z0-9_-]*\.js)') { Die 'Frontend index.html does not reference a main bundle.' }
  if (-not (Test-HttpOk "http://127.0.0.1:$fePort/$($Matches[1])" 5)) { Die 'Frontend main bundle is not served.' }

  Log 'Authentication, trading and STOMP checks.'
  & $py @pyExtra 'ci\scripts\api_checks.py' $base --label smoke --junit (Join-Path $CI_REPORT_DIR 'api-smoke-junit.xml')
  if ($LASTEXITCODE -ne 0) { Die 'Smoke API checks failed.' }

  if (Test-Flag ENABLE_KAFKA) {
    Wait-For 'Kafka outbox relay' 30 2 {
      $total = [int](Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.outbox_events")
      ($total -gt 0) -and ((Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.outbox_events WHERE sent_at IS NULL") -eq '0')
    }
  }
  if (Test-Flag ENABLE_ADVANCED_INSIGHTS) {
    Invoke-Compose ($profiles + @('exec', '-T', 'insights', 'python', '-c', "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/ready', timeout=2)"))
    if ($LASTEXITCODE -ne 0) { Die 'Insights container is not ready.' }
  }
  Log 'Smoke test passed.'
  $succeeded = $true
} finally {
  if (-not $succeeded) {
    $logs = Get-ComposeOutput ($profiles + @('logs', '--no-color', '--tail', '120'))
    $logs | Set-Content -Path (Join-Path $CI_REPORT_DIR 'smoke-compose-logs.txt')
    Warn 'Smoke test failed; container logs saved to smoke-compose-logs.txt.'
  }
  if ($frontendProc) { Stop-ProcessTree $frontendProc.Id }
  Get-NativeOutput 'docker' (@('compose', '-p', $CI_PROJECT, '-f', $CI_COMPOSE_FILE) + $profiles + @('down', '--volumes', '--remove-orphans')) | Out-Null
}
