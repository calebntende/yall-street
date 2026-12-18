# Windows counterpart of build-frontend.sh: npm ci, unit tests (JUnit), production build, artifact archive.
. (Join-Path $PSScriptRoot 'lib.ps1')
if (-not (Test-NodeSupported)) { Stop-Ci 'Node.js >=22.22.3 (or 24.15+/26+) is required for Angular on this node.' }
Set-Location (Join-Path $CiRoot 'client\app')
Write-CiLog "Using Node $(& node.exe --version) / npm $(& npm.cmd --version)"

Invoke-Retry 'npm ci' 3 10 { & npm.cmd ci --no-audit --no-fund --prefer-offline }

$junit = Join-Path $CiReportDir 'frontend-junit.xml'
Write-CiLog 'Running unit tests (non-interactive).'
Invoke-Native 'Frontend unit tests' { & npx.cmd ng test --no-watch --reporters=default --reporters=junit "--output-file=$junit" }
if (-not (Test-Path $junit) -or (Get-Item $junit).Length -eq 0) { Stop-Ci 'Frontend tests ran but produced no JUnit report.' }

Write-CiLog 'Building production bundle.'
Invoke-Native 'Angular production build' { & npx.cmd ng build --configuration production }
if (-not (Test-Path 'dist\leap-client\browser\index.html')) { Stop-Ci 'Production build did not produce dist\leap-client\browser\index.html.' }

# Same archive name as the Linux agent; tar.exe ships with Windows 10+/Server 2019+.
Invoke-Native 'Frontend artifact archive' { & tar.exe -C dist\leap-client -czf (Join-Path $CiStateDir 'frontend-dist.tgz') browser }
Write-CiLog 'Frontend build complete.'
