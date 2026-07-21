[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ReleaseDirectory
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path -LiteralPath $ReleaseDirectory).Path
$Executable = Join-Path $Root "MovSub.exe"
$Report = Join-Path $Root "data\diagnose.json"
if (-not (Test-Path -LiteralPath $Executable -PathType Leaf)) {
    throw "MovSub.exe is missing"
}

$Process = Start-Process `
    -FilePath $Executable `
    -ArgumentList @("--diagnose", "--diagnose-file", $Report) `
    -WorkingDirectory $Root `
    -WindowStyle Hidden `
    -Wait `
    -PassThru
if ($Process.ExitCode -notin @(0, 2)) {
    throw "Diagnostic process failed with exit code $($Process.ExitCode)"
}
if (-not (Test-Path -LiteralPath $Report -PathType Leaf)) {
    throw "Diagnostic report was not created"
}

$Payload = Get-Content -Raw -Encoding UTF8 -LiteralPath $Report | ConvertFrom-Json
$Keys = @($Payload.checks | ForEach-Object { $_.key })
foreach ($Required in @("ffmpeg", "ffprobe", "llama", "llm_model", "asr_model", "nvidia", "data_directory", "disk_space")) {
    if ($Required -notin $Keys) {
        throw "Diagnostic report is missing check: $Required"
    }
}
foreach ($Bundled in @("ffmpeg", "ffprobe", "llama")) {
    $Check = $Payload.checks | Where-Object { $_.key -eq $Bundled }
    if (-not $Check.ok) {
        throw "Bundled runtime check failed: $Bundled - $($Check.detail)"
    }
}
