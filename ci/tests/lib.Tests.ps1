# Regression tests for ci\scripts\lib.ps1 (Pester 5+). Run: Invoke-Pester ci\tests\lib.Tests.ps1
BeforeAll {
  . (Join-Path $PSScriptRoot '..\scripts\lib.ps1')
  $script:Spaced = Join-Path ([IO.Path]::GetTempPath()) "ci path with spaces $PID"
  New-Item -ItemType Directory -Force -Path $script:Spaced | Out-Null
  $script:Shim = Join-Path $script:Spaced 'fakepython.cmd'
  Set-Content -Path $script:Shim -Value '@echo Python 3.12.0' -Encoding ascii
}

AfterAll { Remove-Item $script:Spaced -Recurse -Force -ErrorAction SilentlyContinue }

Describe 'Get-PythonCommand' {
  It 'keeps a single executable path as a complete string, not its first character' {
    $shim = $script:Shim
    Mock Get-Command { [pscustomobject]@{ Source = $shim } } -ParameterFilter { $Name -eq 'python' }
    Mock Test-NativeOk { $true }
    $py = Get-PythonCommand
    $py | Should -BeOfType [string]
    $py.Count | Should -Be 1
    $py[0] | Should -Be $shim
  }
}

Describe 'Get-NativeOutput' {
  It 'runs an executable whose path contains spaces' {
    (Get-NativeOutput $script:Shim @('x')) -join '' | Should -Match 'Python 3.12.0'
  }
  It 'rejects a single-character executable with a clear message' {
    Mock Die { throw "died: $m" }
    { Get-NativeOutput 'C' @() } | Should -Throw '*invalid executable*'
  }
}

Describe 'Test-NodeVersionSupported' {
  It 'accepts <v>' -ForEach @(
    @{ v = 'v22.22.3' }, @{ v = 'v22.23.0' }, @{ v = 'v24.15.0' }, @{ v = 'v24.18.0' }, @{ v = 'v26.0.0' }, @{ v = 'v28.1.0' }) {
    Test-NodeVersionSupported $v | Should -BeTrue
  }
  It 'rejects <v>' -ForEach @(
    @{ v = 'v18.20.8' }, @{ v = 'v22.22.2' }, @{ v = 'v22.3.9' }, @{ v = 'v23.9.0' },
    @{ v = 'v24.14.9' }, @{ v = 'v25.1.0' }, @{ v = 'garbage' }) {
    Test-NodeVersionSupported $v | Should -BeFalse
  }
}
