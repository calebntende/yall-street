# Stage 9 (Windows): optional AWS release. DISABLED unless the pipeline explicitly selects it (DEPLOY_TO_AWS, trusted
# branch, manual approval). Counterpart of deploy-aws.sh; see that file for the required environment. Never creates
# infrastructure. Rollout is delegated to ci\deploy\rollout.ps1 (or rollout.cmd) owned by the infrastructure repository.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

Set-Location $CI_ROOT
if (-not $env:IMAGE_TAG) { Die 'IMAGE_TAG must be set' }

$missing = @('AWS_REGION', 'AWS_ECR_SERVER_REPOSITORY', 'AWS_HEALTH_URL' | Where-Object { -not [Environment]::GetEnvironmentVariable($_) })
if ($missing.Count) {
  Die "AWS deployment prerequisites are not configured: $($missing -join ' '). See 'Deployment' in docs/jenkins-ci-cd.md. No resources were created or changed."
}
if (-not $env:AWS_HEALTH_URL.StartsWith('https://')) { Die 'AWS_HEALTH_URL must use https://.' }
Require-Cmd aws 'Install the AWS CLI v2 on the agent.'
Require-DockerOrExit 'Publishing images to ECR'

$identity = (Get-NativeOutput 'aws' @('sts', 'get-caller-identity', '--query', 'Account', '--output', 'text')) -join ''
if ($LASTEXITCODE -ne 0) { Die 'AWS credentials are missing or invalid (aws sts get-caller-identity failed).' }
Log "Authenticated to AWS account $identity."

function Publish-Image([string]$LocalImage, [string]$RepoUri) {
  $name = $RepoUri -replace '^[^/]+/', ''
  if (-not (Test-NativeOk 'aws' @('ecr', 'describe-repositories', '--repository-names', $name))) {
    Die "ECR repository '$name' does not exist. This pipeline does not create infrastructure."
  }
  if (Test-NativeOk 'aws' @('ecr', 'describe-images', '--repository-name', $name, '--image-ids', "imageTag=$($env:IMAGE_TAG)")) {
    Die "Tag $($env:IMAGE_TAG) already exists in $name; release tags are immutable and are never overwritten."
  }
  Invoke-Native 'docker tag' 'docker' @('tag', $LocalImage, "${RepoUri}:$($env:IMAGE_TAG)")
  Invoke-Native 'docker push' 'docker' @('push', "${RepoUri}:$($env:IMAGE_TAG)")
}

$registry = ($env:AWS_ECR_SERVER_REPOSITORY -split '/')[0]
$password = (Get-NativeOutput 'aws' @('ecr', 'get-login-password', '--region', $env:AWS_REGION)) -join ''
if ($LASTEXITCODE -ne 0 -or -not $password) { Die 'Could not obtain an ECR login password.' }
$password | & docker login --username AWS --password-stdin $registry | Out-Null
if ($LASTEXITCODE -ne 0) { Die 'docker login to ECR failed.' }

Publish-Image (Get-ServerImage) $env:AWS_ECR_SERVER_REPOSITORY
$env:SERVER_IMAGE_URI = "$($env:AWS_ECR_SERVER_REPOSITORY):$($env:IMAGE_TAG)"
if ($env:AWS_ECR_INSIGHTS_REPOSITORY -and (Test-Flag ENABLE_ADVANCED_INSIGHTS)) {
  Publish-Image (Get-InsightsImage) $env:AWS_ECR_INSIGHTS_REPOSITORY
  $env:INSIGHTS_IMAGE_URI = "$($env:AWS_ECR_INSIGHTS_REPOSITORY):$($env:IMAGE_TAG)"
}
Log "Published immutable image(s) tagged $($env:IMAGE_TAG)."

$ps1 = Join-Path $CI_ROOT 'ci\deploy\rollout.ps1'
$cmd = Join-Path $CI_ROOT 'ci\deploy\rollout.cmd'
if (Test-Path $ps1) { & $ps1; if ($LASTEXITCODE -ne 0) { Die 'Rollout hook failed.' } }
elseif (Test-Path $cmd) { & $cmd; if ($LASTEXITCODE -ne 0) { Die 'Rollout hook failed.' } }
else { Die 'Images were published, but no rollout hook exists (ci\deploy\rollout.ps1 or rollout.cmd). The target environment is not defined in this repository, so nothing was deployed.' }

Log "Post-deployment health check: $($env:AWS_HEALTH_URL)"
for ($n = 1; $n -le 30; $n++) {
  if ((Get-HttpText $env:AWS_HEALTH_URL 5) -match '"status"\s*:\s*"UP"') { Log "Deployment of $($env:IMAGE_TAG) is healthy."; exit 0 }
  Start-Sleep -Seconds 10
}
Die "Deployment of $($env:IMAGE_TAG) did not become healthy. Roll back by redeploying the previously released tag (docs/jenkins-ci-cd.md, 'Rollback')."
