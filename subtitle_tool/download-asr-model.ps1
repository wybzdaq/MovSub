[CmdletBinding()]
param(
    [string]$Destination = "",
    [string]$Mirror = "https://hf-mirror.com"
)

$ErrorActionPreference = "Stop"
$ToolRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $Destination) {
    $Destination = Join-Path (Split-Path -Parent $ToolRoot) "models-local\sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
}

$Repository = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
$ExpectedSha256 = "C71F0CE00BEC95B07744E116345E33D8CBBE08CEF896382CF907BF4B51A2CD51"
New-Item -ItemType Directory -Force -Path $Destination | Out-Null

$ExistingModel = Join-Path $Destination "model.int8.onnx"
$ExistingTokens = Join-Path $Destination "tokens.txt"
if ((Test-Path -LiteralPath $ExistingModel) -and (Test-Path -LiteralPath $ExistingTokens)) {
    $ExistingSha256 = (Get-FileHash -LiteralPath $ExistingModel -Algorithm SHA256).Hash
    if ($ExistingSha256 -eq $ExpectedSha256) {
        Write-Host "SenseVoice model already ready: $Destination"
        return
    }
}

foreach ($FileName in @("model.int8.onnx", "tokens.txt")) {
    $Url = "$Mirror/$Repository/resolve/main/$FileName"
    $Output = Join-Path $Destination $FileName
    & curl.exe -L --fail --retry 3 --output $Output $Url
    if ($LASTEXITCODE -ne 0) {
        throw "Download failed: $Url"
    }
}

$ActualSha256 = (Get-FileHash -LiteralPath (Join-Path $Destination "model.int8.onnx") -Algorithm SHA256).Hash
if ($ActualSha256 -ne $ExpectedSha256) {
    throw "SenseVoice SHA-256 mismatch. Expected $ExpectedSha256, got $ActualSha256"
}

Write-Host "SenseVoice model ready: $Destination"
