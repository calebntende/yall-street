# Windows counterpart of build-insights.sh: validated interpreter, recreated venv on interpreter change, full pytest run.
. (Join-Path $PSScriptRoot 'lib.ps1')
$py = Select-Python
Write-CiLog "Using Python $($py.Version) ($($py.Exe))"
Set-Location (Join-Path $CiRoot 'insights')

$venv = Join-Path $CiStateDir 'venv-insights'
$stampFile = Join-Path $venv '.ci-interpreter'
$stamp = "$($py.Exe) $($py.Args -join ' ') $($py.Version)"
if ((Test-Path $venv) -and ((-not (Test-Path $stampFile)) -or ((Get-Content $stampFile -Raw) -ne $stamp))) {
    Write-CiLog "Interpreter changed since the last build; recreating $venv."
    Remove-Item -Recurse -Force $venv
}
if (-not (Test-Path $venv)) {
    $launcherArgs = $py.Args
    Invoke-Native 'Virtual environment creation' { & $py.Exe @launcherArgs -m venv $venv }
    Set-Content -Path $stampFile -Value $stamp -NoNewline
}
$venvPython = Join-Path $venv 'Scripts\python.exe'

Invoke-Retry 'pip install' 3 10 { & $venvPython -m pip install --disable-pip-version-check --quiet -r requirements-dev.txt }

Write-CiLog 'Running pytest.'
Invoke-Native 'Python Insights tests' { & $venvPython -m pytest -q "--junitxml=$(Join-Path $CiReportDir 'insights-junit.xml')" }

Write-CiLog 'Validating service startup.'
$listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
$listener.Start(); $port = $listener.LocalEndpoint.Port; $listener.Stop()
$log = Join-Path $CiStateDir 'insights-startup.log'
$proc = Start-Process -FilePath $venvPython -ArgumentList @('-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', $port) `
    -PassThru -NoNewWindow -RedirectStandardOutput $log -RedirectStandardError "$log.err"
try {
    for ($n = 1; $n -le 20; $n++) {
        try {
            Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 "http://127.0.0.1:$port/ready" | Out-Null
            Write-CiLog 'Insights service answered /ready.'
            exit 0
        } catch { }
        if ($proc.HasExited) { Get-Content $log, "$log.err" | Write-Host; Stop-Ci 'Insights exited during startup.' }
        Start-Sleep -Seconds 1
    }
    Get-Content $log, "$log.err" | Write-Host
    Stop-Ci 'Insights did not answer /ready in time.'
} finally {
    if (-not $proc.HasExited) { Stop-Process -Id $proc.Id -Force }
}
