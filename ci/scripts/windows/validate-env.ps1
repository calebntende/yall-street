# Windows counterpart of validate-env.sh: reports every missing prerequisite at once.
. (Join-Path $PSScriptRoot 'lib.ps1')
$errors = New-Object System.Collections.Generic.List[string]
Write-CiLog 'Validating build tools and configuration files (Windows agent).'

foreach ($f in 'server\pom.xml', 'client\app\package.json', 'client\app\package-lock.json', 'client\app\angular.json',
               'insights\requirements.txt', 'insights\requirements-dev.txt') {
    if (-not (Test-Path (Join-Path $CiRoot $f))) { $errors.Add("Required repository file is missing: $f") }
}
foreach ($tool in 'git', 'npm', 'mvn') {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { $errors.Add("$tool is not on PATH for this node.") }
}

try {
    $javaOk = $false
    foreach ($h in @($env:JAVA_21_HOME, $env:JAVA_HOME) | Where-Object { $_ }) {
        $exe = Join-Path $h 'bin\java.exe'
        if ((Test-Path $exe) -and ((Get-JavaMajor $exe) -eq 21)) { $javaOk = $true; Write-CiLog "Java 21: $h"; break }
    }
    if (-not $javaOk) { $errors.Add('Java 21 not found (set JAVA_21_HOME in the node configuration).') }
} catch { $errors.Add("Java check failed: $($_.Exception.Message)") }

if (Test-NodeSupported) { Write-CiLog "Node: $(& node.exe --version) (meets Angular minimum)" }
else { $errors.Add('Node.js >=22.22.3 (or 24.15+/26+) is required for Angular on this node.') }

$py = Resolve-Python
if ($py.ContainsKey('Error')) { $errors.Add($py.Error) }
else { Write-CiLog "Python: $($py.Version) ($($py.Exe))" }

if (Test-DockerAvailable) { Write-CiLog 'Docker is available.' }
else { Write-CiLog 'Docker is NOT available on this node: container-dependent stages (integration, packaging, smoke, e2e) will be reported as unavailable and skipped.' }

if ($errors.Count -gt 0) {
    [Console]::Error.WriteLine('[ci] ERROR: environment validation failed:')
    $errors | ForEach-Object { [Console]::Error.WriteLine("  - $_") }
    exit 1
}
Write-CiLog 'Environment validation passed.'
