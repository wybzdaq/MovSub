[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$FfmpegDirectory,
    [Parameter(Mandatory = $true)]
    [string]$LlamaDirectory
)

$ErrorActionPreference = "Stop"
$PackagingRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$ToolRoot = Split-Path -Parent $PackagingRoot
$BuildRuntime = Join-Path $ToolRoot ".build-runtime"
$WorkPath = Join-Path $ToolRoot ".pyinstaller-build"
$DistPath = Join-Path $ToolRoot ".pyinstaller-dist"
$ReleasePath = Join-Path $ToolRoot "release"
$VenvPython = Join-Path $ToolRoot ".venv\Scripts\python.exe"

function Assert-ChildPath([string]$Candidate) {
    $RootFull = [IO.Path]::GetFullPath($ToolRoot).TrimEnd('\') + '\'
    $CandidateFull = [IO.Path]::GetFullPath($Candidate)
    if (-not $CandidateFull.StartsWith($RootFull, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to clean path outside tool root: $CandidateFull"
    }
}

foreach ($Path in @($BuildRuntime, $WorkPath, $DistPath, $ReleasePath)) {
    Assert-ChildPath $Path
    if (Test-Path -LiteralPath $Path) {
        Remove-Item -LiteralPath $Path -Recurse -Force
    }
}

$FfmpegSource = (Resolve-Path -LiteralPath $FfmpegDirectory).Path
$LlamaSource = (Resolve-Path -LiteralPath $LlamaDirectory).Path
foreach ($Required in @(
    (Join-Path $FfmpegSource "ffmpeg.exe"),
    (Join-Path $FfmpegSource "ffprobe.exe"),
    (Join-Path $LlamaSource "llama-cli.exe")
)) {
    if (-not (Test-Path -LiteralPath $Required -PathType Leaf)) {
        throw "Required runtime file is missing: $Required"
    }
}

if (-not (Test-Path -LiteralPath $VenvPython -PathType Leaf)) {
    throw "Build virtual environment is missing: $VenvPython"
}

New-Item -ItemType Directory -Path (Join-Path $BuildRuntime "ffmpeg") -Force | Out-Null
New-Item -ItemType Directory -Path (Join-Path $BuildRuntime "llama") -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $FfmpegSource "ffmpeg.exe") -Destination (Join-Path $BuildRuntime "ffmpeg")
Copy-Item -LiteralPath (Join-Path $FfmpegSource "ffprobe.exe") -Destination (Join-Path $BuildRuntime "ffmpeg")

$LlamaPatterns = @(
    "llama-cli.exe",
    "llama-cli-impl.dll",
    "llama-common.dll",
    "llama.dll",
    "mtmd.dll",
    "ggml*.dll",
    "cublas*.dll",
    "cudart64_*.dll",
    "concrt140.dll",
    "libomp140.x86_64.dll",
    "msvcp140*.dll",
    "vccorlib140.dll",
    "vcruntime140*.dll"
)
foreach ($Pattern in $LlamaPatterns) {
    Get-ChildItem -LiteralPath $LlamaSource -Filter $Pattern -File |
        Copy-Item -Destination (Join-Path $BuildRuntime "llama")
}

& $VenvPython -m pip install --no-build-isolation --editable "$ToolRoot[desktop,build]"
if ($LASTEXITCODE -ne 0) { throw "Install build dependencies failed" }

$env:MOVSUB_BUILD_RUNTIME = $BuildRuntime
& $VenvPython -m PyInstaller `
    --noconfirm `
    --clean `
    --workpath $WorkPath `
    --distpath $DistPath `
    (Join-Path $PackagingRoot "MovSub.spec")
if ($LASTEXITCODE -ne 0) { throw "PyInstaller failed" }

New-Item -ItemType Directory -Path $ReleasePath -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $DistPath "MovSub") -Destination (Join-Path $ReleasePath "MovSub") -Recurse
New-Item -ItemType Directory -Path (Join-Path $ReleasePath "MovSub\data") -Force | Out-Null
& (Join-Path $PackagingRoot "smoke-test.ps1") -ReleaseDirectory (Join-Path $ReleasePath "MovSub")
Compress-Archive `
    -LiteralPath (Join-Path $ReleasePath "MovSub") `
    -DestinationPath (Join-Path $ReleasePath "MovSub-portable-win-x64.zip") `
    -CompressionLevel Optimal
Write-Host (Join-Path $ReleasePath "MovSub-portable-win-x64.zip")
