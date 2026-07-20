[CmdletBinding()]
param(
    [string]$Python = "python"
)

$ErrorActionPreference = "Stop"
$env:PIP_DISABLE_PIP_VERSION_CHECK = "1"
$ToolRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$VenvPython = Join-Path $ToolRoot ".venv\Scripts\python.exe"

function Assert-LastExitCode([string]$Step) {
    if ($LASTEXITCODE -ne 0) {
        throw "$Step failed with exit code $LASTEXITCODE"
    }
}

if (-not (Test-Path -LiteralPath $VenvPython)) {
    & $Python -m venv (Join-Path $ToolRoot ".venv")
    Assert-LastExitCode "Create virtual environment"
}

& $VenvPython -m ensurepip --upgrade
Assert-LastExitCode "Bootstrap pip"
& $VenvPython -m pip install "wheel>=0.40"
Assert-LastExitCode "Install wheel"
& $VenvPython -m pip install --no-build-isolation --editable $ToolRoot
Assert-LastExitCode "Install movsub-gen"
& (Join-Path $ToolRoot ".venv\Scripts\movsub-gen.exe") doctor
Assert-LastExitCode "Run environment doctor"
