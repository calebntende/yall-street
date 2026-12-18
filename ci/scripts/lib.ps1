# Shared helpers for the Windows (PowerShell) Jenkins pipeline scripts. Dot-source this file; do not execute it.
# Counterpart of lib.sh: same names, same behaviour, no Bash/WSL/Docker requirement for the build stages.
# Nothing here prints secret values.
#
# Exit codes used by the scripts (the Jenkinsfile maps them):
#   0 = success, 1 = failure, 3 = a prerequisite that is optional on Windows (Docker) is unavailable.

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$script:CI_ROOT = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$script:CI_STATE_DIR = if ($env:CI_STATE_DIR) { $env:CI_STATE_DIR } else { Join-Path $CI_ROOT '.ci' }
$script:CI_REPORT_DIR = if ($env:CI_REPORT_DIR) { $env:CI_REPORT_DIR } else { Join-Path $CI_STATE_DIR 'reports' }
$script:CI_COMPOSE_FILE = Join-Path $CI_ROOT 'ci\docker-compose.ci.yml'
New-Item -ItemType Directory -Force -Path $CI_STATE_DIR, $CI_REPORT_DIR | Out-Null

$script:CI_PROJECT = if ($env:CI_PROJECT) { $env:CI_PROJECT } else { "yallci-local-$PID" }
$env:CI_PROJECT = $CI_PROJECT
$script:CI_DB_NAME = 'leap_trading'
$script:CI_DB_USER = 'leap_app'
$script:CI_SCHEMA = 'leap_247'
$script:EXIT_PREREQ_UNAVAILABLE = 3

if (-not $env:MAVEN_OPTS) { $env:MAVEN_OPTS = '-Xmx768m' }
if (-not $env:NODE_OPTIONS) { $env:NODE_OPTIONS = '--max-old-space-size=1536' }

function Log($m)  { Write-Host "[ci] $m" }
function Warn($m) { [Console]::Error.WriteLine("[ci] WARNING: $m") }
function Die($m, [int]$code = 1) { [Console]::Error.WriteLine("[ci] ERROR: $m"); exit $code }

function Test-Flag([string]$name) { return ([Environment]::GetEnvironmentVariable($name) -eq 'true') }

function Test-Cmd([string]$name) { return [bool](Get-Command $name -ErrorAction SilentlyContinue) }

function Require-Cmd([string]$name, [string]$hint = '') {
  if (-not (Test-Cmd $name)) { Die "Required command not found on this agent: $name. $hint" }
}

# Runs a native command and fails the script on a non-zero exit code (PowerShell does not do this by itself).
function Invoke-Native {
  param([Parameter(Mandatory)][string]$What, [Parameter(Mandatory)][string]$File, [string[]]$Arguments = @())
  & $File @Arguments
  if ($LASTEXITCODE -ne 0) { Die "$What failed with exit code $LASTEXITCODE." }
}

# Runs a native command, returns its stdout lines, never throws on stderr output; $LASTEXITCODE is preserved.
function Get-NativeOutput([string]$File, [string[]]$Arguments = @()) {
  Assert-ExecutableName $File 'Get-NativeOutput'
  $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
  try { $out = & $File @Arguments 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $old }
  return $out
}

# Guards against an executable path that was split or indexed into a single character (e.g. 'C' from 'C:\Program Files\...').
function Assert-ExecutableName([string]$File, [string]$Caller) {
  if ([string]::IsNullOrWhiteSpace($File) -or ($File.Length -eq 1 -and -not (Test-Cmd $File))) {
    Die "$Caller received an invalid executable '$File' (length $($File.Length)); the full executable path was probably indexed or unwrapped."
  }
}

function Test-NativeOk([string]$File, [string[]]$Arguments = @()) {
  $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
  try { & $File @Arguments *> $null; return ($LASTEXITCODE -eq 0) } catch { return $false } finally { $ErrorActionPreference = $old }
}

# Bounded retry: Retry <attempts> <delay-seconds> <description> <scriptblock that returns $true on success>
function Retry([int]$Attempts, [int]$Delay, [string]$What, [scriptblock]$Action) {
  for ($n = 1; $n -le $Attempts; $n++) {
    $ok = $false
    try {
      # Command output is shown; only the final [bool] the action emits decides success.
      foreach ($item in @(& $Action)) { if ($item -is [bool]) { $ok = $item } else { Write-Host $item } }
    } catch { $ok = $false }
    if ($ok) { return $true }
    if ($n -ge $Attempts) { Warn "$What failed after $Attempts attempts."; return $false }
    Warn "$What failed (attempt $n/$Attempts); retrying in ${Delay}s."
    Start-Sleep -Seconds $Delay
  }
  return $false
}

# Polls a scriptblock until it returns $true. Wait-For <description> <attempts> <delay-seconds> <scriptblock>
function Wait-For([string]$What, [int]$Attempts, [int]$Delay, [scriptblock]$Check) {
  for ($n = 1; $n -le $Attempts; $n++) {
    $ok = $false
    try { $ok = [bool](& $Check) } catch { $ok = $false }
    if ($ok) { Log "$What is ready."; return }
    if ($n -lt $Attempts) { Start-Sleep -Seconds $Delay }
  }
  Die "$What did not become ready after $Attempts checks (${Delay}s apart)."
}

function Get-FreePort {
  $l = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
  $l.Start(); $p = $l.LocalEndpoint.Port; $l.Stop()
  return $p
}

function Test-TcpPort([string]$HostName, [int]$Port) {
  $c = [System.Net.Sockets.TcpClient]::new()
  try { $c.Connect($HostName, $Port); return $true } catch { return $false } finally { $c.Close() }
}

function Test-HttpOk([string]$Url, [int]$TimeoutSec = 3) {
  try { $r = Invoke-WebRequest -UseBasicParsing -Uri $Url -TimeoutSec $TimeoutSec; return ($r.StatusCode -ge 200 -and $r.StatusCode -lt 300) } catch { return $false }
}

function Get-HttpText([string]$Url, [int]$TimeoutSec = 5) {
  try { return (Invoke-WebRequest -UseBasicParsing -Uri $Url -TimeoutSec $TimeoutSec).Content } catch { return '' }
}

# --- Java ---------------------------------------------------------------------------------------------------------
function Get-JavaMajor([string]$JavaExe) {
  $out = Get-NativeOutput $JavaExe @('-version')
  foreach ($line in $out) { if ($line -match 'version "(\d+)') { return [int]$Matches[1] } }
  return 0
}

function Select-Java21 {
  $candidates = New-Object System.Collections.Generic.List[string]
  foreach ($v in @($env:JAVA_21_HOME, $env:JAVA_HOME)) { if ($v) { $candidates.Add($v) } }
  foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:ProgramW6432)) {
    if (-not $base) { continue }
    foreach ($vendor in 'Java', 'Eclipse Adoptium', 'Microsoft', 'Amazon Corretto', 'Zulu', 'BellSoft', 'Semeru') {
      $dir = Join-Path $base $vendor
      if (Test-Path $dir) { Get-ChildItem $dir -Directory -ErrorAction SilentlyContinue | ForEach-Object { $candidates.Add($_.FullName) } }
    }
  }
  $onPath = Get-Command java -ErrorAction SilentlyContinue
  if ($onPath) { $candidates.Add((Split-Path (Split-Path $onPath.Source -Parent) -Parent)) }
  foreach ($c in $candidates) {
    $exe = Join-Path $c 'bin\java.exe'
    if (-not (Test-Path $exe)) { continue }
    if ((Get-JavaMajor $exe) -eq 21) {
      $env:JAVA_HOME = $c
      $env:PATH = (Join-Path $c 'bin') + [IO.Path]::PathSeparator + $env:PATH
      return
    }
  }
  Die 'Java 21 is required (pom.xml sets java.version=21). Install a JDK 21 or set JAVA_21_HOME on the agent.'
}

function Test-Java21 {
  try { & { Select-Java21 } } catch { return $false }
  return $true
}

# --- Node / npm ---------------------------------------------------------------------------------------------------
$script:NodeExe = $null   # set only when a pinned Node had to be fetched
$script:NpmCli = $null

# Evaluates Angular's engines range ^22.22.3 || ^24.15.0 || >=26.0.0 per major line (odd majors 23/25 are unsupported).
function Test-NodeVersionSupported([string]$Version) {
  if ($Version -notmatch '^v?(\d+)\.(\d+)\.(\d+)') { return $false }
  $v = [version]"$($Matches[1]).$($Matches[2]).$($Matches[3])"
  if ($v.Major -eq 22) { return ($v -ge [version]'22.22.3') }
  if ($v.Major -eq 24) { return ($v -ge [version]'24.15.0') }
  return ($v.Major -ge 26)
}

function Test-NodeSupported {
  if (-not (Test-Cmd node)) { return $false }
  $ver = (Get-NativeOutput 'node' @('--version') | Select-Object -First 1)
  return (Test-NodeVersionSupported $ver)
}

function Get-NpmCli {
  $npm = Get-Command npm -ErrorAction Stop
  $dir = Split-Path $npm.Source -Parent
  foreach ($p in (Join-Path $dir 'node_modules\npm\bin\npm-cli.js'), (Join-Path $dir '..\lib\node_modules\npm\bin\npm-cli.js')) {
    if (Test-Path $p) { return (Resolve-Path $p).Path }
  }
  return $null
}

# Angular 22 needs Node ^22.22.3 || ^24.15.0 || >=26. Same fallback as run-local.sh / lib.sh.
function Select-Node {
  if (Test-NodeSupported) { return }
  Require-Cmd npm 'Install Node.js >=22.22.3, or npm so a pinned Node can be fetched.'
  $have = if (Test-Cmd node) { (Get-NativeOutput 'node' @('--version')) -join '' } else { 'missing' }
  Log "Node $have is below Angular's minimum; using Node 22.22.3 via npm."
  $env:npm_config_package_lock = 'false'
  $out = Get-NativeOutput 'npm' @('exec', '--yes', '--package=node@22.22.3', '--', 'node', '-p', 'process.execPath')
  Remove-Item Env:\npm_config_package_lock -ErrorAction SilentlyContinue
  $nodeBin = ($out | Where-Object { $_ -and (Test-Path $_.Trim()) } | Select-Object -Last 1)
  if (-not $nodeBin) { Die 'Could not fetch Node 22.22.3 (npm registry unreachable?).' }
  $script:NodeExe = $nodeBin.Trim()
  $script:NpmCli = Get-NpmCli
  $env:PATH = (Split-Path $script:NodeExe -Parent) + [IO.Path]::PathSeparator + $env:PATH
  if (-not (Test-NodeSupported)) { Die 'Could not activate a Node.js version supported by Angular.' }
}

# npm.cmd would use the Node sitting next to it, so when a pinned Node was fetched run npm-cli.js with that Node.
function Invoke-Npm([string[]]$Arguments) {
  if ($script:NodeExe -and $script:NpmCli) { & $script:NodeExe $script:NpmCli @Arguments } else { & npm @Arguments }
}

# Runs an Angular CLI entry point through node directly (no .cmd shims, no shell quoting differences).
function Invoke-Ng([string[]]$Arguments) {
  $ng = Join-Path (Get-Location).Path 'node_modules\@angular\cli\bin\ng.js'
  if (-not (Test-Path $ng)) { Die 'node_modules\@angular\cli is missing; npm ci must run first.' }
  & node $ng @Arguments
}

# --- Maven --------------------------------------------------------------------------------------------------------
function Get-MavenCommand {
  $wrapper = Join-Path $CI_ROOT 'server\mvnw.cmd'
  if (Test-Path $wrapper) { return $wrapper }
  $mvn = Get-Command mvn -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($mvn) { return [string]$mvn.Source }
  return $null
}

function Invoke-Mvn([string[]]$Arguments) {
  $mvn = Get-MavenCommand
  if (-not $mvn) { Die 'Neither server\mvnw.cmd nor mvn is available.' }
  & $mvn -B -ntp @Arguments
}

# --- Python -------------------------------------------------------------------------------------------------------
# Returns @(file, args...) for a Python >= 3.9 interpreter ('python', 'python3' or the 'py -3' launcher).
# The array is returned with the unary comma so a one-element result is not unwrapped into a plain string,
# which made $py[0] the first character of the path ('C' for 'C:\Program Files\...').
function Get-PythonCommand {
  foreach ($c in @(@('python'), @('python3'), @('py', '-3'))) {
    $cmd = Get-Command $c[0] -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $cmd) { continue }
    $file = [string]$cmd.Source
    $extra = [string[]]@($c | Select-Object -Skip 1)
    if (Test-NativeOk $file ($extra + @('-c', 'import sys, venv; sys.exit(0 if sys.version_info >= (3, 9) else 1)'))) {
      return ,([string[]](@($file) + $extra))
    }
  }
  return $null
}

function Invoke-Python([string[]]$Arguments) {
  $py = Get-PythonCommand
  if (-not $py) { Die 'Python >= 3.9 with the venv module is required.' }
  $extra = [string[]]@($py | Select-Object -Skip 1)
  & $py[0] @extra @Arguments
}

# --- Docker / Compose (only needed for the container stages) --------------------------------------------------------
function Test-Docker { return ((Test-Cmd docker) -and (Test-NativeOk 'docker' @('info'))) }

function Test-ComposeV2 { return ((Test-Cmd docker) -and (Test-NativeOk 'docker' @('compose', 'version'))) }

# Container stages need Docker. On Windows it is optional: exit 3 tells Jenkins the stage could not run (UNSTABLE,
# or a failure when the job requires it) instead of pretending the checks passed.
function Require-DockerOrExit([string]$Stage) {
  if (-not (Test-Docker)) {
    Die "$Stage needs a reachable Docker daemon with Compose v2, which this Windows agent does not provide. The stage did NOT run; its checks were not performed." $EXIT_PREREQ_UNAVAILABLE
  }
  if (-not (Test-ComposeV2)) { Die 'Docker Compose v2 is not available (docker compose version failed).' }
}

function Invoke-Compose([string[]]$Arguments) {
  Load-CiEnv
  & docker compose -p $CI_PROJECT -f $CI_COMPOSE_FILE @Arguments
}

function Get-ComposeOutput([string[]]$Arguments) {
  Load-CiEnv
  return (Get-NativeOutput 'docker' (@('compose', '-p', $CI_PROJECT, '-f', $CI_COMPOSE_FILE) + $Arguments))
}

function New-Secret([int]$Bytes) {
  $b = New-Object byte[] $Bytes
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
  return (($b | ForEach-Object { $_.ToString('x2') }) -join '')
}

# Per-build random secrets live only in a file inside the workspace and are never echoed.
function Load-CiEnv {
  $file = Join-Path $CI_STATE_DIR 'ci.env'
  if (-not (Test-Path $file)) {
    @("CI_DB_PASSWORD=$(New-Secret 16)", "JWT_SECRET=$(New-Secret 32)", "WS_RELAY_PASSCODE=$(New-Secret 12)") |
      Set-Content -Path $file -Encoding ascii
  }
  foreach ($line in Get-Content $file) {
    if ($line -match '^([A-Z_]+)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process') }
  }
  $env:CI_PROJECT = $CI_PROJECT
  # Never forward a developer's real Fauxnance key; CI points market data at an unreachable local URL.
  $env:FAUXNANCE_API_KEY = 'ci-placeholder-not-a-real-key'
  $env:FAUXNANCE_BASE_URL = 'http://127.0.0.1:9/v1'
}

function Get-ImageTag      { if ($env:IMAGE_TAG) { $env:IMAGE_TAG } else { 'local' } }
function Get-ServerImage   { if ($env:SERVER_IMAGE) { $env:SERVER_IMAGE } else { "yall-street-server:$(Get-ImageTag)" } }
function Get-InsightsImage { if ($env:INSIGHTS_IMAGE) { $env:INSIGHTS_IMAGE } else { "yall-street-insights:$(Get-ImageTag)" } }

function Invoke-PsqlCi([string]$Sql, [string]$Db = $CI_DB_NAME) {
  $out = Get-ComposeOutput @('exec', '-T', 'postgres', 'psql', '-U', $CI_DB_USER, '-d', $Db, '-v', 'ON_ERROR_STOP=1', '-tA', '-c', $Sql)
  if ($LASTEXITCODE -ne 0) { Die "psql failed: $($out -join ' ')" }
  return (($out -join "`n").Trim())
}

function Get-HostPortOf([string]$Service, [string]$ContainerPort) {
  $out = Get-ComposeOutput @('port', $Service, $ContainerPort)
  $last = ($out | Where-Object { $_ -match ':\d+\s*$' } | Select-Object -Last 1)
  if ($last -match ':(\d+)\s*$') { return $Matches[1] }
  return ''
}

# --- Backend jar --------------------------------------------------------------------------------------------------
$script:JarPidFile = Join-Path $CI_STATE_DIR 'server-jar.pid'

# Runs the packaged jar on the agent against the CI database. Extra args are KEY=VALUE overrides.
function Start-Jar([int]$Port, [int]$DbPort, [string[]]$Overrides = @()) {
  Select-Java21
  Load-CiEnv
  $jar = Join-Path $CI_ROOT 'server\target\team-skeleton.jar'
  if (-not (Test-Path $jar)) { Die 'server\target\team-skeleton.jar is missing; the backend build stage must run first.' }
  # Run from a scratch dir so the app never picks up a developer's ..\.env file.
  $work = Join-Path $CI_STATE_DIR 'jar-run'
  New-Item -ItemType Directory -Force -Path $work | Out-Null
  $vars = [ordered]@{
    SERVER_PORT = "$Port"; SPRING_PROFILES_ACTIVE = 'dev'
    DB_URL = "jdbc:postgresql://127.0.0.1:$DbPort/$($CI_DB_NAME)?currentSchema=$CI_SCHEMA"
    DB_USERNAME = $CI_DB_USER; DB_PASSWORD = $env:CI_DB_PASSWORD; JWT_SECRET = $env:JWT_SECRET
    FAUXNANCE_API_KEY = $env:FAUXNANCE_API_KEY; FAUXNANCE_BASE_URL = $env:FAUXNANCE_BASE_URL
    APP_KAFKA_ENABLED = 'false'; PYTHON_INTELLIGENCE_ENABLED = 'false'; WS_RELAY_ENABLED = 'false'
    WS_ALLOWED_ORIGINS = "http://localhost:4200,http://localhost:8083,http://127.0.0.1:$Port"
  }
  foreach ($o in $Overrides) { $k, $v = $o -split '=', 2; $vars[$k] = $v }
  foreach ($k in $vars.Keys) { [Environment]::SetEnvironmentVariable($k, [string]$vars[$k], 'Process') }
  $log = Join-Path $CI_STATE_DIR 'server-jar.log'
  $p = Start-Process -FilePath (Join-Path $env:JAVA_HOME 'bin\java.exe') -ArgumentList @('-Xmx384m', '-jar', "`"$jar`"") `
        -WorkingDirectory $work -RedirectStandardOutput $log -RedirectStandardError "$log.err" -WindowStyle Hidden -PassThru
  $p.Id | Set-Content -Path $script:JarPidFile
}

# Kills the whole process tree (taskkill /T) so no child outlives the build.
function Stop-ProcessTree([int]$ProcessId) {
  if (Get-Process -Id $ProcessId -ErrorAction SilentlyContinue) {
    & taskkill.exe /PID $ProcessId /T /F *> $null
  }
}

function Stop-Jar {
  if (-not (Test-Path $script:JarPidFile)) { return }
  $jarPid = [int](Get-Content $script:JarPidFile | Select-Object -First 1)
  Stop-ProcessTree $jarPid
  Remove-Item $script:JarPidFile -Force -ErrorAction SilentlyContinue
}

function Show-LogTail([string]$Path, [int]$Lines = 40) {
  foreach ($p in $Path, "$Path.err") { if (Test-Path $p) { Get-Content $p -Tail $Lines | ForEach-Object { [Console]::Error.WriteLine($_) } } }
}

function Test-HealthUp([string]$Base) { return ((Get-HttpText "$Base/actuator/health" 3) -match '"status"\s*:\s*"UP"') }

# Fails clearly (and shows the log tail) if the jar exits before becoming healthy.
function Wait-Jar([string]$Base, [int]$Attempts = 60) {
  $log = Join-Path $CI_STATE_DIR 'server-jar.log'
  for ($n = 1; $n -le $Attempts; $n++) {
    if (Test-HealthUp $Base) { Log "Backend jar is healthy at $Base."; return }
    if (Test-Path $script:JarPidFile) {
      $jarPid = [int](Get-Content $script:JarPidFile | Select-Object -First 1)
      if (-not (Get-Process -Id $jarPid -ErrorAction SilentlyContinue)) { Show-LogTail $log; Die 'Backend jar exited before becoming healthy.' }
    }
    Start-Sleep -Seconds 2
  }
  Show-LogTail $log
  Die "Backend jar did not report UP at $Base after $Attempts checks."
}

# Creates a .tgz with the bsdtar that ships with Windows 10 1803+/Server 2019+.
function Require-Tar { if (-not (Test-Cmd tar)) { Die 'tar.exe was not found (it ships with Windows 10 1803+ / Server 2019+).' } }
