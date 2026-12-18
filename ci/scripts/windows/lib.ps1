# Shared helpers for the Windows (native PowerShell) Jenkins scripts. Dot-source this file; do not execute it.
# Mirrors ci/scripts/lib.sh: nothing here prints secret values.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0

$script:CiRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$script:CiStateDir = if ($env:CI_STATE_DIR) { $env:CI_STATE_DIR } else { Join-Path $CiRoot '.ci' }
$script:CiReportDir = if ($env:CI_REPORT_DIR) { $env:CI_REPORT_DIR } else { Join-Path $CiStateDir 'reports' }
New-Item -ItemType Directory -Force -Path $CiStateDir, $CiReportDir | Out-Null

# Same caps as lib.sh so a build fits on a small shared VM.
if (-not $env:MAVEN_OPTS) { $env:MAVEN_OPTS = '-Xmx768m' }
if (-not $env:NODE_OPTIONS) { $env:NODE_OPTIONS = '--max-old-space-size=1536' }
$env:CI = 'true'

# Supported Python range for the Insights service (pydantic 2.10.6 / pydantic-core 2.27 / PyO3): 3.10 - 3.13, 3.12 preferred.
$script:PyMinMinor = 10
$script:PyMaxMinor = 13

function Write-CiLog([string]$Message) { Write-Host "[ci] $Message" }
function Stop-Ci([string]$Message) { [Console]::Error.WriteLine("[ci] ERROR: $Message"); exit 1 }

# Runs a native command and stops the script with that command's exit code when it fails.
function Invoke-Native([string]$What, [scriptblock]$Command) {
    & $Command
    if ($LASTEXITCODE -ne 0) { [Console]::Error.WriteLine("[ci] ERROR: $What failed with exit code $LASTEXITCODE."); exit $LASTEXITCODE }
}

function Invoke-Retry([string]$What, [int]$Attempts, [int]$DelaySeconds, [scriptblock]$Command) {
    for ($n = 1; $n -le $Attempts; $n++) {
        & $Command
        if ($LASTEXITCODE -eq 0) { return }
        if ($n -lt $Attempts) { Write-Warning "$What failed (attempt $n/$Attempts); retrying in ${DelaySeconds}s."; Start-Sleep -Seconds $DelaySeconds }
    }
    Stop-Ci "$What failed after $Attempts attempts."
}

function Get-JavaMajor([string]$JavaExe) {
    $previous = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = (& $JavaExe -version 2>&1 | Out-String) } catch { return $null } finally { $ErrorActionPreference = $previous }
    if ($out -match 'version "(\d+)') { return [int]$Matches[1] }
    return $null
}

# Java 21 is the build target. JAVA_21_HOME wins, then JAVA_HOME, then java on PATH.
function Select-Java21 {
    $homes = @($env:JAVA_21_HOME, $env:JAVA_HOME) | Where-Object { $_ }
    foreach ($h in $homes) {
        $exe = Join-Path $h 'bin\java.exe'
        if ((Test-Path $exe) -and ((Get-JavaMajor $exe) -eq 21)) { $env:JAVA_HOME = $h; $env:PATH = "$h\bin;$env:PATH"; return }
    }
    $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($cmd -and ((Get-JavaMajor $cmd.Source) -eq 21)) { $env:JAVA_HOME = Split-Path (Split-Path $cmd.Source); return }
    Stop-Ci 'Java 21 is required (pom.xml sets java.version=21). Set JAVA_21_HOME in the node configuration or install a JDK 21.'
}

function Test-NodeSupported {
    $cmd = Get-Command node.exe -ErrorAction SilentlyContinue
    if (-not $cmd) { return $false }
    $v = [version]((& node.exe --version).TrimStart('v'))
    # Angular 22: Node ^22.22.3 || ^24.15.0 || >=26
    return (($v.Major -eq 22 -and ($v.Minor -gt 22 -or ($v.Minor -eq 22 -and $v.Build -ge 3))) -or ($v.Major -eq 24 -and $v.Minor -ge 15) -or $v.Major -ge 26)
}

function Get-PythonVersion([string[]]$Command) {
    $previous = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try {
        $exe = $Command[0]; $rest = @($Command | Select-Object -Skip 1)
        $out = & $exe @rest -c 'import sys; print("%d.%d.%d" % sys.version_info[:3])' 2>$null
        if ($LASTEXITCODE -ne 0) { return $null }
        return ($out | Select-Object -First 1)
    } catch { return $null } finally { $ErrorActionPreference = $previous }
}

function Test-PythonSupported([string]$Version) {
    if (-not $Version -or $Version -notmatch '^3\.(\d+)\.') { return $false }
    $minor = [int]$Matches[1]
    return ($minor -ge $PyMinMinor -and $minor -le $PyMaxMinor)
}

# Returns @{ Exe; Args; Version } or @{ Error = <message> }. An explicit CI_PYTHON_EXE is never silently replaced.
function Resolve-Python {
    if ($env:PYO3_USE_ABI3_FORWARD_COMPATIBILITY) {
        return @{ Error = 'PYO3_USE_ABI3_FORWARD_COMPATIBILITY is set; it bypasses the PyO3 interpreter check and is not allowed in CI.' }
    }
    if ($env:CI_PYTHON_EXE) {
        $cmd = Get-Command $env:CI_PYTHON_EXE -ErrorAction SilentlyContinue
        if (-not $cmd) { return @{ Error = "CI_PYTHON_EXE='$($env:CI_PYTHON_EXE)' was not found on this agent." } }
        $version = Get-PythonVersion @($cmd.Source)
        if (-not (Test-PythonSupported $version)) {
            $shown = if ($version) { $version } else { 'unknown' }
            return @{ Error = "CI_PYTHON_EXE='$($env:CI_PYTHON_EXE)' is Python $shown; Python Insights supports 3.$PyMinMinor-3.$PyMaxMinor (3.12 preferred)." }
        }
        return @{ Exe = $cmd.Source; Args = @(); Version = $version }
    }
    $candidates = @(@('py', '-3.12'), @('py', '-3.13'), @('py', '-3.11'), @('py', '-3.10'), @('python3.12'), @('python'))
    foreach ($c in $candidates) {
        $cmd = Get-Command $c[0] -ErrorAction SilentlyContinue
        if (-not $cmd) { continue }
        $launcherArgs = @($c | Select-Object -Skip 1)
        $version = Get-PythonVersion (@($cmd.Source) + $launcherArgs)
        if (Test-PythonSupported $version) { return @{ Exe = $cmd.Source; Args = $launcherArgs; Version = $version } }
    }
    return @{ Error = "No supported Python (3.$PyMinMinor-3.$PyMaxMinor) found. Install Python 3.12 and/or set CI_PYTHON_EXE in the node configuration." }
}

function Select-Python {
    $py = Resolve-Python
    if ($py.ContainsKey('Error')) { Stop-Ci $py.Error }
    return $py
}

function Test-DockerAvailable {
    if (-not (Get-Command docker.exe -ErrorAction SilentlyContinue)) { return $false }
    & docker.exe info *> $null
    return ($LASTEXITCODE -eq 0)
}
