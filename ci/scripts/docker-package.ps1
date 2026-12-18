# Stage 7 (Windows): validate Compose files and build the repository's existing Docker images. Counterpart of docker-package.sh.
# Needs Docker (exit 3 when unavailable). Nothing is pushed from this script.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Set-Location $CI_ROOT
if (-not $env:IMAGE_TAG) { Die 'IMAGE_TAG (<short-sha>-<build-number>) must be set' }
Require-DockerOrExit 'Docker packaging'
Load-CiEnv

# An empty env file keeps a developer's local .env (with a real API key) out of the validation.
$emptyEnv = Join-Path $CI_STATE_DIR 'empty.env'
'' | Set-Content -Path $emptyEnv

Log 'Validating docker-compose.yml with every profile (variables resolved with placeholder values only).'
Invoke-Native 'docker compose config (docker-compose.yml)' 'docker' @('compose', '--env-file', $emptyEnv, '-f', 'docker-compose.yml',
  '--profile', 'kafka', '--profile', 'insights', '--profile', 'relay', '--profile', 'app', 'config', '--quiet')
Log 'Validating ci/docker-compose.ci.yml.'
$env:SERVER_IMAGE = Get-ServerImage; $env:INSIGHTS_IMAGE = Get-InsightsImage
Invoke-Native 'docker compose config (ci/docker-compose.ci.yml)' 'docker' @('compose', '--env-file', $emptyEnv, '-p', $CI_PROJECT, '-f', 'ci/docker-compose.ci.yml',
  '--profile', 'kafka', '--profile', 'insights', '--profile', 'relay', '--profile', 'app', 'config', '--quiet')

if (-not (Test-Path 'server\target\team-skeleton.jar')) { Die 'server\target\team-skeleton.jar is missing; server/Dockerfile copies it, so the backend build must run first.' }
Log 'run-local.sh is the Linux startup script; its Bash syntax check runs on Linux agents only.'

$commit = if ($env:GIT_COMMIT) { $env:GIT_COMMIT } else { 'unknown' }
$build = if ($env:BUILD_NUMBER) { $env:BUILD_NUMBER } else { '0' }
$labels = @('--label', "org.opencontainers.image.revision=$commit", '--label', "org.opencontainers.image.version=$($env:IMAGE_TAG)",
            '--label', "com.yallstreet.ci.project=$CI_PROJECT", '--label', "com.yallstreet.ci.build=$build")

Log "Building $(Get-ServerImage)"
if (-not (Retry 2 15 'server image build' { & docker build @labels -t (Get-ServerImage) server; $LASTEXITCODE -eq 0 })) { Die 'Server image build failed.' }
Log "Building $(Get-InsightsImage)"
if (-not (Retry 2 15 'insights image build' { & docker build @labels -t (Get-InsightsImage) insights; $LASTEXITCODE -eq 0 })) { Die 'Insights image build failed.' }

$report = Join-Path $CI_REPORT_DIR 'images.txt'
$info = Get-NativeOutput 'docker' @('image', 'inspect', (Get-ServerImage), (Get-InsightsImage), '--format', '{{index .RepoTags 0}} {{.Size}} bytes')
if ($LASTEXITCODE -ne 0) { Die 'Built images cannot be inspected.' }
$info | Tee-Object -FilePath $report | ForEach-Object { Write-Host $_ }
@("SERVER_IMAGE=$(Get-ServerImage)", "INSIGHTS_IMAGE=$(Get-InsightsImage)") | Set-Content -Path (Join-Path $CI_STATE_DIR 'images.env')
Log 'Docker packaging passed. Images are local to this agent; nothing was published.'
