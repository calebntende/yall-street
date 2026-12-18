# Stage 4 (Windows): integration tests. Counterpart of integration-tests.sh.
#   1. existing embedded-Kafka pipeline test (*PipelineTest)  -- needs no Docker, always runs
#   2-4. Flyway, API/STOMP checks and SQL invariants against an isolated PostgreSQL -- need Docker (exit 3 if absent)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Select-Java21
$FlywayVersion = '11.7.2'   # same version the Spring Boot parent manages and run-local.sh uses
$migrations = ((Join-Path $CI_ROOT 'server\src\main\resources\db\migration') -replace '\\', '/')
$devMigrations = ((Join-Path $CI_ROOT 'server\src\main\resources\db\dev') -replace '\\', '/')

Log 'Running existing integration-style backend tests (*PipelineTest, embedded Kafka).'
Push-Location (Join-Path $CI_ROOT 'server')
try {
  Invoke-Mvn @('test', '-DargLine=-Xmx768m', '-Dtest=*PipelineTest', '-Dsurefire.failIfNoSpecifiedTests=false')
  if ($LASTEXITCODE -ne 0) { Die "Pipeline tests failed with exit code $LASTEXITCODE." }
} finally { Pop-Location }

Require-DockerOrExit 'The database integration checks (Flyway, API, STOMP, ledger invariants)'
$python = Get-PythonCommand
if (-not $python) { Die 'Python >= 3.9 is required to run api_checks.py.' }

function Invoke-Flyway([string]$Goal, [string]$Db, [string]$Locations) {
  Push-Location (Join-Path $CI_ROOT 'server')
  try {
    Invoke-Mvn @('-q', "org.flywaydb:flyway-maven-plugin:${FlywayVersion}:$Goal",
      "-Dflyway.url=jdbc:postgresql://127.0.0.1:$($script:DbPort)/$Db",
      "-Dflyway.user=$CI_DB_USER", "-Dflyway.password=$($env:CI_DB_PASSWORD)",
      "-Dflyway.schemas=$CI_SCHEMA", "-Dflyway.defaultSchema=$CI_SCHEMA", "-Dflyway.locations=$Locations")
    if ($LASTEXITCODE -ne 0) { Die "Flyway $Goal on $Db failed." }
  } finally { Pop-Location }
}

function Assert-SqlZero([string]$What, [string]$Sql) {
  $v = Invoke-PsqlCi $Sql
  if ($v -ne '0') { Die "Invariant violated: $What (count=$v)." }
  Log "OK: $What"
}

try {
  Log "Starting isolated PostgreSQL (project $CI_PROJECT)."
  $up = Retry 2 15 'PostgreSQL startup' { Invoke-Compose @('up', '-d', '--wait', '--wait-timeout', '90', 'postgres'); $LASTEXITCODE -eq 0 }
  if (-not $up) { Die 'PostgreSQL did not start.' }
  $script:DbPort = Get-HostPortOf 'postgres' '5432'
  if (-not $script:DbPort) { Die 'Could not determine the PostgreSQL host port.' }
  Load-CiEnv

  Log 'Flyway: applying the production migration set (no dev seed data) to an empty database.'
  Invoke-PsqlCi "CREATE DATABASE leap_migration_only OWNER $CI_DB_USER" 'postgres' | Out-Null
  Invoke-Flyway 'migrate' 'leap_migration_only' "filesystem:$migrations"
  Invoke-Flyway 'validate' 'leap_migration_only' "filesystem:$migrations"
  $failed = Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE NOT success" 'leap_migration_only'
  if ($failed -ne '0') { Die "Flyway history on the clean database contains $failed failed migrations." }
  $applied = Invoke-PsqlCi "SELECT count(*) FROM $CI_SCHEMA.flyway_schema_history WHERE success" 'leap_migration_only'
  Log "Production migration set applied cleanly ($applied migrations)."

  Log 'Starting the packaged jar (dev profile, optional services OFF) against the CI database.'
  $port = Get-FreePort
  Start-Jar $port ([int]$script:DbPort)
  $base = "http://127.0.0.1:$port"
  Wait-Jar $base 90

  # The app ran Flyway (migration + dev seed) and Hibernate ddl-auto=validate on startup; re-validate explicitly.
  Invoke-Flyway 'validate' $CI_DB_NAME "filesystem:$migrations,filesystem:$devMigrations"
  Log 'Flyway history validated for the application database.'

  $maxTrade = Invoke-PsqlCi "SELECT coalesce(max(id),0) FROM $CI_SCHEMA.trade_history"
  $maxOrder = Invoke-PsqlCi "SELECT coalesce(max(id),0) FROM $CI_SCHEMA.order_history WHERE status='EXECUTED'"

  $py = $python[0]; $pyExtra = @($python | Select-Object -Skip 1)
  & $py @pyExtra (Join-Path $CI_ROOT 'ci\scripts\api_checks.py') $base --label integration --junit (Join-Path $CI_REPORT_DIR 'api-integration-junit.xml')
  if ($LASTEXITCODE -ne 0) { Die 'API integration checks failed.' }

  Log 'Checking ledger invariants in the database.'
  Assert-SqlZero 'no account has a negative cash balance' "SELECT count(*) FROM $CI_SCHEMA.accounts WHERE cash_balance < 0"
  Assert-SqlZero 'no portfolio position has a non-positive quantity' "SELECT count(*) FROM $CI_SCHEMA.portfolio_positions WHERE quantity <= 0"
  Assert-SqlZero 'every executed order in this run has exactly one matching trade' `
    "SELECT abs((SELECT count(*) FROM $CI_SCHEMA.order_history WHERE status='EXECUTED' AND id > $maxOrder) - (SELECT count(*) FROM $CI_SCHEMA.trade_history WHERE id > $maxTrade))"
  Assert-SqlZero 'executed order totals equal quantity x unit price' `
    "SELECT count(*) FROM $CI_SCHEMA.trade_history WHERE id > $maxTrade AND abs(total_value - quantity * unit_price) > 0.0001"

  Log 'Integration stage passed.'
} finally {
  Stop-Jar
  Get-NativeOutput 'docker' @('compose', '-p', $CI_PROJECT, '-f', $CI_COMPOSE_FILE, 'down', '--volumes', '--remove-orphans') | Out-Null
}
