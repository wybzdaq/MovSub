package com.lzz.movsub.speech

import android.os.Build
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.QnnConfig
import com.lzz.movsub.audio.AudioSnapshot
import com.lzz.movsub.model.InstalledModelPack
import com.lzz.movsub.model.ModelPackManifest
import com.lzz.movsub.session.SourceLanguage
import java.io.File

data class QnnMoonshinePaths(
    val encoder: File,
    val decoder: File,
    val tokens: File,
    val encoderContext: File,
    val decoderContext: File
) {
    companion object {
        fun from(pack: InstalledModelPack, cacheRoot: File): QnnMoonshinePaths {
            val cache = File(cacheRoot, pack.root.name).canonicalFile.apply { mkdirs() }
            return QnnMoonshinePaths(
                encoder = pack.file(requireNotNull(pack.manifest.asr.encoder)).canonicalFile,
                decoder = pack.file(requireNotNull(pack.manifest.asr.decoder)).canonicalFile,
                tokens = pack.file(requireNotNull(pack.manifest.asr.tokens)).canonicalFile,
                encoderContext = File(cache, "encoder.bin").canonicalFile,
                decoderContext = File(cache, "decoder.bin").canonicalFile
            )
        }
    }
}

data class SpeechRecognitionResult(
    val text: String,
    val language: SourceLanguage,
    val capturedAtMs: Long,
    val inferenceMs: Long
)

interface SpeechRecognitionEngine : AutoCloseable {
    fun recognize(snapshot: AudioSnapshot): SpeechRecognitionResult
}

class SherpaQnnMoonshineEngine private constructor(
    private val recognizer: OfflineRecognizer,
    private val language: SourceLanguage
) : SpeechRecognitionEngine {
    override fun recognize(snapshot: AudioSnapshot): SpeechRecognitionResult {
        val startedAt = System.nanoTime()
        val samples = FloatArray(snapshot.samples.size) { index ->
            snapshot.samples[index] / 32768.0f
        }
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, snapshot.sampleRate)
            recognizer.decode(stream)
            SpeechRecognitionResult(
                text = recognizer.getResult(stream).text.trim(),
                language = language,
                capturedAtMs = snapshot.capturedAtMs,
                inferenceMs = (System.nanoTime() - startedAt) / 1_000_000L
            )
        } finally {
            stream.release()
        }
    }

    override fun close() {
        recognizer.release()
    }

    companion object {
        fun create(
            nativeLibraryDir: File,
            cacheRoot: File,
            pack: InstalledModelPack
        ): SherpaQnnMoonshineEngine {
            require(pack.manifest.asr.engine == ModelPackManifest.ASR_ENGINE)
            QnnDeviceCompatibility.requireSupportedSoc(Build.SOC_MODEL)
            val paths = QnnMoonshinePaths.from(pack, cacheRoot)
            listOf(paths.encoder, paths.decoder, paths.tokens).forEach { file ->
                require(file.isFile && file.length() > 0L) { "Missing ASR model file: ${file.name}" }
            }

            val extractedRuntime = QnnRuntimeLayout.requireExtracted(nativeLibraryDir)
            OfflineRecognizer.prependAdspLibraryPath(extractedRuntime.absolutePath)
            val qnn = QnnConfig(
                backendLib = "libQnnHtp.so",
                contextBinary = "${paths.encoderContext.absolutePath},${paths.decoderContext.absolutePath}",
                systemLib = "libQnnSystem.so"
            )
            val model = OfflineModelConfig(
                moonshine = OfflineMoonshineModelConfig(
                    encoder = paths.encoder.absolutePath,
                    decoder = paths.decoder.absolutePath,
                    qnnConfig = qnn
                ),
                numThreads = 1,
                provider = "qnn",
                tokens = paths.tokens.absolutePath
            )
            return SherpaQnnMoonshineEngine(
                recognizer = OfflineRecognizer(
                    assetManager = null,
                    config = OfflineRecognizerConfig(modelConfig = model)
                ),
                language = pack.manifest.language
            )
        }
    }
}
