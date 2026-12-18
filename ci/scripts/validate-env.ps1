# Stage 2 (Windows): fail early, with every missing prerequisite listed at once. Counterpart of validate-env.sh.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib.ps1"

$errors = New-Object System.Collections.Generic.List[string]
Log "Validating build tools and configuration files on $([Environment]::OSVersion.VersionString)."

foreach ($f in 'server\pom.xml', 'server\Dockerfile', 'client\app\package.json', 'client\app\package-lock.json',
               'client\app\angular.json', 'insights\requirements.txt', 'insights\requirements-dev.txt',
               'insights\Dockerfile', 'docker-compose.yml', 'run-local.sh', 'ci\docker-compose.ci.yml') {
  if (-not (Test-Path (Join-Path $CI_ROOT $f))) { $errors.Add("Required repository file is missing: $f") }
}

if (Test-Cmd git) { Log "Git: $((Get-NativeOutput 'git' @('--version')) -join ' ')" } else { $errors.Add('git is not installed or not on PATH.') }

if (Test-Java21) {
  Select-Java21
  Log "Java: $((Get-NativeOutput (Join-Path $env:JAVA_HOME 'bin\java.exe') @('-version')) | Select-Object -First 1)"
} else {
  $errors.Add('Java 21 not found (set JAVA_21_HOME or install a JDK 21).')
}

$mvn = Get-MavenCommand
if ($mvn) { Log "Maven: $(if ($mvn -like '*mvnw.cmd') { 'wrapper (server\mvnw.cmd)' } else { $mvn })" }
else { $errors.Add('Neither server\mvnw.cmd nor mvn is available.') }

if (Test-Cmd node) {
  Log "Node: $((Get-NativeOutput 'node' @('--version')) -join ' ')$(if (Test-NodeSupported) { ' (meets Angular minimum)' } else { ' (below Angular minimum; a pinned Node 22.22.3 will be fetched through npm during the frontend build)' })"
} else {
  $errors.Add('node is not installed or not on PATH (Node.js >=22.22.3 is required for Angular).')
}
if (Test-Cmd npm) { Log "npm: $((Get-NativeOutput 'npm' @('--version')) -join ' ')" } else { $errors.Add('npm is not installed or not on PATH.') }

$py = Get-PythonCommand
if ($py) {
  $pyArgs = [string[]]@($py | Select-Object -Skip 1)
  Log "Python: $((Get-NativeOutput $py[0] ($pyArgs + @('--version'))) -join ' ') [$($py[0])]"
}
else { $errors.Add('Python >= 3.9 with the venv module is required (python, python3 or the py launcher).') }

if (-not (Test-Cmd tar)) { $errors.Add('tar.exe is not available (ships with Windows 10 1803+ / Server 2019+); needed for the frontend artifact.') }

# Docker is optional on Windows: the container stages report UNSTABLE ("not run") when it is missing.
if (Test-Docker) {
  if (Test-ComposeV2) { Log "Docker: available; Compose v2 present (container stages will run)." }
  else { Warn 'Docker is running but Compose v2 is missing; container stages will not run.' }
} else {
  Warn 'Docker is not available on this Windows agent. Integration (database), Docker Packaging and Smoke stages cannot run and will be reported UNSTABLE; builds, unit tests and the embedded-Kafka pipeline test still run.'
}

if ($errors.Count -gt 0) {
  [Console]::Error.WriteLine('[ci] ERROR: environment validation failed:')
  $errors | ForEach-Object { [Console]::Error.WriteLine("  - $_") }
  exit 1
}
Log 'Environment validation passed.'
