[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet("auto", "ja", "en")]
    [string]$Language,

    [Parameter(Mandatory = $true)]
    [string]$AsrDirectory,

    [Parameter(Mandatory = $true)]
    [string]$TranslationDirectory,

    [Parameter(Mandatory = $true)]
    [string]$OutputZip,

    [string]$Version = "1.0.0",
    [ValidateRange(500, 30000)]
    [int]$MaxWindowMs = 5000
)

$ErrorActionPreference = "Stop"

$asrRoot = (Resolve-Path -LiteralPath $AsrDirectory).Path
$translationRoot = (Resolve-Path -LiteralPath $TranslationDirectory).Path
$outputPath = [System.IO.Path]::GetFullPath($OutputZip)

$asrInputs = if ($Language -eq "auto") {
    if (Test-Path -LiteralPath (Join-Path $asrRoot "model.bin") -PathType Leaf) {
        [ordered]@{
            "asr/model.bin" = Join-Path $asrRoot "model.bin"
            "asr/tokens.txt" = Join-Path $asrRoot "tokens.txt"
        }
    } else {
        [ordered]@{
            "asr/libmodel.so" = Join-Path $asrRoot "libmodel.so"
            "asr/tokens.txt" = Join-Path $asrRoot "tokens.txt"
        }
    }
} else {
    [ordered]@{
        "asr/libencoder.so" = Join-Path $asrRoot "libencoder.so"
        "asr/libdecoder.so" = Join-Path $asrRoot "libdecoder.so"
        "asr/tokens.txt" = Join-Path $asrRoot "tokens.txt"
    }
}

$inputs = [ordered]@{}
foreach ($entry in $asrInputs.GetEnumerator()) {
    $inputs[$entry.Key] = $entry.Value
}
$translationInputs = [ordered]@{
    "translation/encoder.onnx" = Join-Path $translationRoot "NLLB_encoder.onnx"
    "translation/decoder.onnx" = Join-Path $translationRoot "NLLB_decoder.onnx"
    "translation/cache_initializer.onnx" = Join-Path $translationRoot "NLLB_cache_initializer.onnx"
    "translation/embed_and_lm_head.onnx" = Join-Path $translationRoot "NLLB_embed_and_lm_head.onnx"
    "translation/sentencepiece_bpe.model" = Join-Path $translationRoot "sentencepiece_bpe.model"
}
foreach ($entry in $translationInputs.GetEnumerator()) {
    $inputs[$entry.Key] = $entry.Value
}

foreach ($source in $inputs.Values) {
    if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
        throw "Missing required model file: $source"
    }
}

$staging = Join-Path ([System.IO.Path]::GetTempPath()) ("movsub-pack-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $staging | Out-Null

try {
    $files = [ordered]@{}
    foreach ($entry in $inputs.GetEnumerator()) {
        $destination = Join-Path $staging ($entry.Key.Replace("/", [System.IO.Path]::DirectorySeparatorChar))
        New-Item -ItemType Directory -Path ([System.IO.Path]::GetDirectoryName($destination)) -Force | Out-Null
        Copy-Item -LiteralPath $entry.Value -Destination $destination
        $copied = Get-Item -LiteralPath $destination
        $files[$entry.Key] = [ordered]@{
            sha256 = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant()
            sizeBytes = $copied.Length
        }
    }

    $manifest = [ordered]@{
        schemaVersion = 1
        packId = "movsub-$Language-offline"
        language = $Language
        version = $Version
        asr = if ($Language -eq "auto") {
            $senseVoice = [ordered]@{
                engine = "sherpa-onnx-qnn-sense-voice"
                tokens = "asr/tokens.txt"
                maxWindowMs = $MaxWindowMs
            }
            if ($asrInputs.Contains("asr/model.bin")) {
                $senseVoice.contextBinary = "asr/model.bin"
            } else {
                $senseVoice.model = "asr/libmodel.so"
            }
            $senseVoice
        } else {
            [ordered]@{
                engine = "sherpa-onnx-qnn-moonshine"
                encoder = "asr/libencoder.so"
                decoder = "asr/libdecoder.so"
                tokens = "asr/tokens.txt"
                maxWindowMs = $MaxWindowMs
            }
        }
        translation = [ordered]@{
            engine = "nllb-onnx"
            encoder = "translation/encoder.onnx"
            decoder = "translation/decoder.onnx"
            cacheInitializer = "translation/cache_initializer.onnx"
            embedAndLmHead = "translation/embed_and_lm_head.onnx"
            tokenizer = "translation/sentencepiece_bpe.model"
        }
        files = $files
    }

    $manifestJson = $manifest | ConvertTo-Json -Depth 8
    [System.IO.File]::WriteAllText(
        (Join-Path $staging "manifest.json"),
        $manifestJson,
        [System.Text.UTF8Encoding]::new($false)
    )
    New-Item -ItemType Directory -Path ([System.IO.Path]::GetDirectoryName($outputPath)) -Force | Out-Null
    if (Test-Path -LiteralPath $outputPath) {
        throw "Output already exists: $outputPath"
    }
    Add-Type -AssemblyName System.IO.Compression
    $outputStream = [System.IO.File]::Open(
        $outputPath,
        [System.IO.FileMode]::CreateNew,
        [System.IO.FileAccess]::Write,
        [System.IO.FileShare]::None
    )
    try {
        $archive = [System.IO.Compression.ZipArchive]::new(
            $outputStream,
            [System.IO.Compression.ZipArchiveMode]::Create,
            $false
        )
        try {
            $zipSources = [ordered]@{ "manifest.json" = Join-Path $staging "manifest.json" }
            foreach ($entry in $inputs.GetEnumerator()) {
                $zipSources[$entry.Key] = Join-Path $staging ($entry.Key.Replace("/", [System.IO.Path]::DirectorySeparatorChar))
            }
            foreach ($entry in $zipSources.GetEnumerator()) {
                $zipEntry = $archive.CreateEntry(
                    $entry.Key,
                    [System.IO.Compression.CompressionLevel]::NoCompression
                )
                $sourceStream = [System.IO.File]::OpenRead($entry.Value)
                $destinationStream = $zipEntry.Open()
                try {
                    $sourceStream.CopyTo($destinationStream)
                } finally {
                    $destinationStream.Dispose()
                    $sourceStream.Dispose()
                }
            }
        } finally {
            $archive.Dispose()
        }
    } catch {
        $outputStream.Dispose()
        Remove-Item -LiteralPath $outputPath -Force -ErrorAction SilentlyContinue
        throw
    } finally {
        $outputStream.Dispose()
    }
    Write-Host "Created MovSub model pack: $outputPath"
} finally {
    if (Test-Path -LiteralPath $staging) {
        Remove-Item -LiteralPath $staging -Recurse -Force
    }
}
