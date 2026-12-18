# Windows counterpart of build-backend.sh: Java 21 compile, unit tests (JUnit), jar.
# *PipelineTest classes start an embedded Kafka broker and run in the integration stage (Docker-capable agents only).
. (Join-Path $PSScriptRoot 'lib.ps1')
Select-Java21
Set-Location (Join-Path $CiRoot 'server')
Write-CiLog "Java home: $env:JAVA_HOME"

& mvn.cmd -B -ntp dependency:go-offline -q
if ($LASTEXITCODE -ne 0) { Write-Warning 'go-offline failed; the build will resolve on demand.' }

Write-CiLog 'Compiling and running unit tests.'
Invoke-Native 'Maven build' { & mvn.cmd -B -ntp clean package '-DargLine=-Xmx512m' '-Dtest=!*PipelineTest' '-Dsurefire.failIfNoSpecifiedTests=false' }
if (-not (Test-Path 'target\team-skeleton.jar')) { Stop-Ci 'Expected server\target\team-skeleton.jar was not produced.' }
Write-CiLog 'Backend artifact: target\team-skeleton.jar'
