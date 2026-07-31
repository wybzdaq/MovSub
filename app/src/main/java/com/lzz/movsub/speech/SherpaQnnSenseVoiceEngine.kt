package com.lzz.movsub.speech

import android.os.Build
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.QnnConfig
import com.lzz.movsub.audio.AudioSnapshot
import com.lzz.movsub.model.InstalledModelPack
import com.lzz.movsub.model.ModelPackManifest
import com.lzz.movsub.session.SourceLanguage
import java.io.File

object QnnDeviceCompatibility {
    const val TARGET_SOC = "SM8850"
    const val HTP_ARCHITECTURE = "V81"

    fun requireSupportedSoc(socModel: String) {
        require(socModel.contains(TARGET_SOC, ignoreCase = true)) {
            "当前 APK 的 QNN $HTP_ARCHITECTURE 运行库仅支持 $TARGET_SOC；检测到 $socModel"
        }
    }
}

object GeneratedQnnCacheRecovery {
    fun <T> run(cacheDirectory: File, generated: Boolean, initialize: () -> T): T {
        if (!generated) return initialize()
        return try {
            initialize()
        } catch (firstFailure: Exception) {
            check(!cacheDirectory.exists() || cacheDirectory.deleteRecursively()) {
                "Unable to clear QNN context cache: ${cacheDirectory.absolutePath}"
            }
            check(cacheDirectory.mkdirs() || cacheDirectory.isDirectory) {
                "Unable to recreate QNN context cache: ${cacheDirectory.absolutePath}"
            }
            try {
                initialize()
            } catch (secondFailure: Exception) {
                secondFailure.addSuppressed(firstFailure)
                throw secondFailure
            }
        }
    }
}

data class QnnSenseVoicePaths(
    val model: File?,
    val tokens: File,
    val contextBinary: File
) {
    companion object {
        fun from(pack: InstalledModelPack, cacheRoot: File): QnnSenseVoicePaths {
            val manifest = pack.manifest.asr
            val generatedContext = manifest.contextBinary == null
            val cache = if (generatedContext) {
                File(cacheRoot, pack.root.name).canonicalFile.apply { mkdirs() }
            } else {
                null
            }
            return QnnSenseVoicePaths(
                model = manifest.model?.let { pack.file(it).canonicalFile },
                tokens = pack.file(requireNotNull(pack.manifest.asr.tokens)).canonicalFile,
                contextBinary = manifest.contextBinary?.let { pack.file(it).canonicalFile }
                    ?: File(requireNotNull(cache), "sense-voice.bin").canonicalFile
            )
        }
    }
}

class SherpaQnnSenseVoiceEngine private constructor(
    private val recognizer: OfflineRecognizer,
    private val fallbackLanguage: SourceLanguage
) : SpeechRecognitionEngine {
    override fun recognize(snapshot: AudioSnapshot): SpeechRecognitionResult {
        val startedAt = System.nanoTime()
        val samples = FloatArray(snapshot.samples.size) { index -> snapshot.samples[index] / 32768.0f }
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, snapshot.sampleRate)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            val detected = DetectedLanguageMapper.fromSherpa(result.lang)
                ?: fallbackLanguage.takeUnless { it == SourceLanguage.AUTO }
                ?: throw IllegalStateException("SenseVoice detected unsupported language: ${result.lang}")
            SpeechRecognitionResult(
                text = result.text.trim(),
                language = detected,
                capturedAtMs = snapshot.capturedAtMs,
                inferenceMs = (System.nanoTime() - startedAt) / 1_000_000L
            )
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()

    companion object {
        fun create(
            nativeLibraryDir: File,
            cacheRoot: File,
            pack: InstalledModelPack,
            requestedLanguage: SourceLanguage
        ): SherpaQnnSenseVoiceEngine {
            require(pack.manifest.asr.engine == ModelPackManifest.ASR_ENGINE_SENSE_VOICE)
            QnnDeviceCompatibility.requireSupportedSoc(Build.SOC_MODEL)
            val paths = QnnSenseVoicePaths.from(pack, cacheRoot)
            listOfNotNull(paths.model, paths.tokens).forEach { file ->
                require(file.isFile && file.length() > 0L) { "Missing ASR model file: ${file.name}" }
            }
            if (paths.model == null) {
                require(paths.contextBinary.isFile && paths.contextBinary.length() > 0L) {
                    "Missing precompiled ASR context: ${paths.contextBinary.name}"
                }
            }
            val extractedRuntime = QnnRuntimeLayout.requireExtracted(nativeLibraryDir)
            OfflineRecognizer.prependAdspLibraryPath(extractedRuntime.absolutePath)
            val model = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = paths.model?.absolutePath.orEmpty(),
                    language = requestedLanguage.senseVoiceCode().ifEmpty { "auto" },
                    useInverseTextNormalization = true,
                    qnnConfig = QnnConfig(
                        backendLib = "libQnnHtp.so",
                        systemLib = "libQnnSystem.so",
                        contextBinary = paths.contextBinary.absolutePath
                    )
                ),
                numThreads = 1,
                provider = "qnn",
                tokens = paths.tokens.absolutePath
            )
            val recognizer = GeneratedQnnCacheRecovery.run(
                cacheDirectory = requireNotNull(paths.contextBinary.parentFile),
                generated = paths.model != null
            ) {
                OfflineRecognizer(
                    assetManager = null,
                    config = OfflineRecognizerConfig(modelConfig = model)
                )
            }
            return SherpaQnnSenseVoiceEngine(
                recognizer = recognizer,
                fallbackLanguage = requestedLanguage
            )
        }
    }
}

object SpeechRecognitionEngineFactory {
    fun create(
        nativeLibraryDir: File,
        cacheRoot: File,
        pack: InstalledModelPack,
        requestedLanguage: SourceLanguage
    ): SpeechRecognitionEngine =
        when (pack.manifest.asr.engine) {
            ModelPackManifest.ASR_ENGINE_MOONSHINE ->
                SherpaQnnMoonshineEngine.create(nativeLibraryDir, cacheRoot, pack)
            ModelPackManifest.ASR_ENGINE_SENSE_VOICE ->
                SherpaQnnSenseVoiceEngine.create(nativeLibraryDir, cacheRoot, pack, requestedLanguage)
            ModelPackManifest.ASR_ENGINE_FUNASR_NANO ->
                SherpaCpuFunAsrNanoEngine.create(pack, requestedLanguage)
            else -> error("Unsupported ASR engine: ${pack.manifest.asr.engine}")
        }
}

internal fun SourceLanguage.senseVoiceCode(): String = when (this) {
    SourceLanguage.AUTO -> ""
    SourceLanguage.JAPANESE -> "ja"
    SourceLanguage.ENGLISH -> "en"
    SourceLanguage.CHINESE -> "zh"
}
