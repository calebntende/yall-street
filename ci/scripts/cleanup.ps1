# Stage 10 (Windows, runs in `post { always }`): remove only the resources created by THIS build. Counterpart of cleanup.sh.
# Everything is selected by the unique Compose project name / image label; unrelated containers, images,
# networks, volumes and shared development stacks are never touched.
$ErrorActionPreference = 'Continue'
. "$PSScriptRoot\lib.ps1"
$ErrorActionPreference = 'Continue'

if (-not $CI_PROJECT.StartsWith('yallci-')) {
  Warn "Refusing to clean up: CI_PROJECT '$CI_PROJECT' does not start with 'yallci-'."
  exit 0
}

Log "Cleaning up resources of project $CI_PROJECT."
Stop-Jar

if (Test-Docker) {
  if (Test-ComposeV2) {
    Get-NativeOutput 'docker' @('compose', '-p', $CI_PROJECT, '-f', $CI_COMPOSE_FILE, '--profile', 'app', '--profile', 'kafka', '--profile', 'relay',
      '--profile', 'insights', 'down', '--volumes', '--remove-orphans') | Out-Null
  }
  $label = "com.docker.compose.project=$CI_PROJECT"
  $ids = @(Get-NativeOutput 'docker' @('ps', '-aq', '--filter', "label=$label") | Where-Object { $_ })
  if ($ids.Count) { Get-NativeOutput 'docker' (@('rm', '-f', '-v') + $ids) | Out-Null }
  $nets = @(Get-NativeOutput 'docker' @('network', 'ls', '-q', '--filter', "label=$label") | Where-Object { $_ })
  if ($nets.Count) { Get-NativeOutput 'docker' (@('network', 'rm') + $nets) | Out-Null }
  $vols = @(Get-NativeOutput 'docker' @('volume', 'ls', '-q', '--filter', "label=$label") | Where-Object { $_ })
  if ($vols.Count) { Get-NativeOutput 'docker' (@('volume', 'rm') + $vols) | Out-Null }
  $imgs = @(Get-NativeOutput 'docker' @('images', '-q', '--filter', "label=com.yallstreet.ci.project=$CI_PROJECT") | Where-Object { $_ })
  if ($imgs.Count) { Get-NativeOutput 'docker' (@('rmi', '-f') + $imgs) | Out-Null }
}

# Temporary runtime files; reports stay for archiving, the secrets file always goes.
foreach ($p in 'ci.env', 'jar-run', 'frontend-serve', 'server-jar.pid') {
  Remove-Item -Recurse -Force -ErrorAction SilentlyContinue (Join-Path $CI_STATE_DIR $p)
}
Log 'Cleanup finished.'
exit 0
