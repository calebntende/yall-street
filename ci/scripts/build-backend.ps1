# Stage 3b (Windows): Spring Boot compile, unit tests, jar. Counterpart of build-backend.sh.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Select-Java21
Set-Location (Join-Path $CI_ROOT 'server')
Log "Java: $((Get-NativeOutput (Join-Path $env:JAVA_HOME 'bin\java.exe') @('-version')) | Select-Object -First 1)"

# Tests named *PipelineTest start an embedded Kafka broker; they run in stage 4 (RUN_INTEGRATION_TESTS).
$ok = Retry 2 10 'Maven dependency resolution' { Invoke-Mvn @('dependency:go-offline', '-q'); $LASTEXITCODE -eq 0 }
if (-not $ok) { Warn 'go-offline failed; the build will resolve on demand.' }

Log 'Compiling and running unit tests.'
Invoke-Mvn @('clean', 'package', '-DargLine=-Xmx512m', '-Dtest=!*PipelineTest', '-Dsurefire.failIfNoSpecifiedTests=false')
if ($LASTEXITCODE -ne 0) { Die "Maven build failed with exit code $LASTEXITCODE." }

$jar = 'target\team-skeleton.jar'
if (-not (Test-Path $jar)) { Die 'Expected server\target\team-skeleton.jar was not produced.' }
Log "Backend artifact: $((Get-Item $jar).Length) bytes"
