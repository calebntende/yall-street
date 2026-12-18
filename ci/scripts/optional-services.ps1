# Stage 5 (Windows): optional features (Kafka, RabbitMQ relay, Python Insights). Counterpart of optional-services.sh.
# Flags map onto the application's EXISTING settings: APP_KAFKA_ENABLED, WS_RELAY_ENABLED, PYTHON_INTELLIGENCE_ENABLED.
# Kafka and RabbitMQ run as containers, so an explicitly enabled feature without Docker FAILS the build (exit 1).
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

if (-not (Test-Flag ENABLE_KAFKA) -and -not (Test-Flag ENABLE_RABBITMQ) -and -not (Test-Flag ENABLE_ADVANCED_INSIGHTS)) {
  Log 'No optional services enabled; the application keeps its defaults (Kafka, RabbitMQ relay and Python Insights OFF).'
  exit 0
}
if (-not (Test-Docker) -or -not (Test-ComposeV2)) {
  Die 'Optional services were explicitly enabled but need Docker (PostgreSQL, Kafka, RabbitMQ run as containers) and it is unavailable on this Windows agent. Install Docker or disable ENABLE_KAFKA / ENABLE_RABBITMQ / ENABLE_ADVANCED_INSIGHTS.'
}
$python = Get-PythonCommand
if (-not $python) { Die 'Python >= 3.9 is required to run api_checks.py.' }

$insightsProc = $null
try {
  Load-CiEnv
  $services = @('postgres'); $profiles = @()
  $overrides = @('WS_ALLOWED_ORIGINS=http://localhost:4200,http://localhost:8083')

  if (Test-Flag ENABLE_KAFKA) {
    $kafkaPort = Get-FreePort
    $env:CI_KAFKA_PORT = "$kafkaPort"
    $services += 'kafka'; $profiles += @('--profile', 'kafka')
    $overrides += @('APP_KAFKA_ENABLED=true', "KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:$kafkaPort", 'KAFKA_PARTITIONS=1')
  }
  if (Test-Flag ENABLE_RABBITMQ) { $services += 'rabbitmq'; $profiles += @('--profile', 'relay') }

  Log "Starting optional infrastructure: $($services -join ' ')"
  $up = Retry 2 20 'optional services startup' { Invoke-Compose ($profiles + @('up', '-d', '--wait', '--wait-timeout', '180') + $services); $LASTEXITCODE -eq 0 }
  if (-not $up) { Die 'Optional infrastructure did not start.' }
  $dbPort = [int](Get-HostPortOf 'postgres' '5432')

  if (Test-Flag ENABLE_RABBITMQ) {
    $relayPort = Get-HostPortOf 'rabbitmq' '61613'
    if (-not $relayPort) { Die 'RabbitMQ STOMP port 61613 is not published; is the rabbitmq_stomp plugin enabled?' }
    Wait-For 'RabbitMQ STOMP listener' 30 2 { Test-TcpPort '127.0.0.1' ([int]$relayPort) }
    $overrides += @('WS_RELAY_ENABLED=true', 'WS_RELAY_HOST=127.0.0.1', "WS_RELAY_PORT=$relayPort", 'WS_RELAY_LOGIN=leap_ci', "WS_RELAY_PASSCODE=$($env:WS_RELAY_PASSCODE)")
  }

  if (Test-Flag ENABLE_ADVANCED_INSIGHTS) {
    $venvPy = Join-Path $CI_STATE_DIR 'venv-insights\Scripts\python.exe'
    if (-not (Test-Path $venvPy)) { Die 'Insights virtualenv is missing; the Python build stage must run first.' }
    $insightsPort = Get-FreePort
    $log = Join-Path $CI_STATE_DIR 'insights-optional.log'
    $insightsProc = Start-Process -FilePath $venvPy -ArgumentList @('-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', "$insightsPort") `
      -WorkingDirectory (Join-Path $CI_ROOT 'insights') -RedirectStandardOutput $log -RedirectStandardError "$log.err" -WindowStyle Hidden -PassThru
    Wait-For 'Python Insights /ready' 30 1 { Test-HttpOk "http://127.0.0.1:$insightsPort/ready" 2 }
    try {
      $reply = Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$insightsPort/api/v1/intelligence/classify-intent" `
        -ContentType 'application/json' -Body '{"message":"How is my portfolio performing?"}' -TimeoutSec 5 | ConvertTo-Json -Compress
    } catch { Die "Python Insights classify-intent call failed: $($_.Exception.Message)" }
    if ($reply -notmatch '"intent"') { Die "Unexpected Insights response: $reply" }
    $overrides += @('PYTHON_INTELLIGENCE_ENABLED=true', "PYTHON_INTELLIGENCE_URL=http://127.0.0.1:$insightsPort", 'PYTHON_INTELLIGENCE_TIMEOUT_SECONDS=5')
  }

  $port = Get-FreePort
  Start-Jar $port $dbPort $overrides
  $base = "http://127.0.0.1:$port"
  Wait-Jar $base 90

  if (Test-Flag ENABLE_KAFKA) { Log "Kafka-enabled health: $(Get-HttpText "$base/actuator/health" 3)" }

  $py = $python[0]; $pyExtra = @($python | Select-Object -Skip 1)
  & $py @pyExtra (Join-Path $CI_ROOT 'ci\scripts\api_checks.py') $base --label optional --junit (Join-Path $CI_REPORT_DIR 'api-optional-junit.xml')
  if ($LASTEXITCODE -ne 0) { Die 'Optional-services API checks failed.' }

  if (Test-Flag ENABLE_KAFKA) {
    Log 'Verifying the transactional outbox is relayed to Kafka.'
    Wait-For 'outbox relay to drain outbox_events to Kafka' 30 2 {
      $total = [int](Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.outbox_events")
      $pending = Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.outbox_events WHERE sent_at IS NULL"
      ($total -gt 0) -and ($pending -eq '0')
    }
    $topics = Get-ComposeOutput (@('--profile', 'kafka', 'exec', '-T', 'kafka', '/opt/kafka/bin/kafka-topics.sh', '--bootstrap-server', 'localhost:19092', '--list'))
    if (-not ($topics -join '').Trim()) { Die 'Kafka has no topics although Kafka is enabled.' }
    Log "Kafka topics: $($topics -join ' ')"
  }

  if (Test-Flag ENABLE_RABBITMQ) {
    $conns = @(Get-ComposeOutput @('--profile', 'relay', 'exec', '-T', 'rabbitmq', 'rabbitmqctl', 'list_connections', 'name') | Where-Object { $_ -match 'ranch|172\.|:' }).Count
    if ($conns -lt 1) { Die 'RabbitMQ shows no client connection from the STOMP relay.' }
    Log "RabbitMQ reports $conns client connection(s) from the application relay."
  }

  Log 'Optional services stage passed.'
} finally {
  Stop-Jar
  if ($insightsProc) { Stop-ProcessTree $insightsProc.Id }
  Get-NativeOutput 'docker' @('compose', '-p', $CI_PROJECT, '-f', $CI_COMPOSE_FILE, '--profile', 'kafka', '--profile', 'relay', '--profile', 'insights', 'down', '--volumes', '--remove-orphans') | Out-Null
}
