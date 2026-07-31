package com.lzz.movsub.speech

import com.k2fsa.sherpa.onnx.OfflineFunAsrNanoModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.lzz.movsub.audio.AudioSnapshot
import com.lzz.movsub.model.InstalledModelPack
import com.lzz.movsub.model.ModelPackManifest
import com.lzz.movsub.session.SourceLanguage
import java.io.File

data class CpuFunAsrNanoPaths(
    val encoderAdaptor: File,
    val llm: File,
    val embedding: File,
    val tokenizer: File
) {
    companion object {
        fun from(pack: InstalledModelPack): CpuFunAsrNanoPaths {
            val manifest = pack.manifest.asr
            return CpuFunAsrNanoPaths(
                encoderAdaptor = pack.file(requireNotNull(manifest.encoderAdaptor)).canonicalFile,
                llm = pack.file(requireNotNull(manifest.llm)).canonicalFile,
                embedding = pack.file(requireNotNull(manifest.embedding)).canonicalFile,
                tokenizer = pack.file(requireNotNull(manifest.tokenizer)).canonicalFile
            )
        }
    }
}

class SherpaCpuFunAsrNanoEngine private constructor(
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
                ?: SourceLanguage.JAPANESE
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
        fun create(pack: InstalledModelPack, requestedLanguage: SourceLanguage): SherpaCpuFunAsrNanoEngine {
            require(pack.manifest.asr.engine == ModelPackManifest.ASR_ENGINE_FUNASR_NANO)
            val paths = CpuFunAsrNanoPaths.from(pack)
            listOf(paths.encoderAdaptor, paths.llm, paths.embedding).forEach { file ->
                require(file.isFile && file.length() > 0L) { "Missing ASR model file: ${file.name}" }
            }
            require(paths.tokenizer.exists()) { "Missing ASR tokenizer: ${paths.tokenizer.name}" }
            val model = OfflineModelConfig(
                funasrNano = OfflineFunAsrNanoModelConfig(
                    encoderAdaptor = paths.encoderAdaptor.absolutePath,
                    llm = paths.llm.absolutePath,
                    embedding = paths.embedding.absolutePath,
                    tokenizer = paths.tokenizer.absolutePath,
                    language = requestedLanguage.funasrNanoCode(),
                    itn = true
                ),
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
                provider = "cpu"
            )
            return SherpaCpuFunAsrNanoEngine(
                recognizer = OfflineRecognizer(
                    assetManager = null,
                    config = OfflineRecognizerConfig(modelConfig = model)
                ),
                fallbackLanguage = requestedLanguage
            )
        }
    }
}

internal fun SourceLanguage.funasrNanoCode(): String = when (this) {
    SourceLanguage.AUTO -> ""
    SourceLanguage.JAPANESE -> "ja"
    SourceLanguage.ENGLISH -> "en"
    SourceLanguage.CHINESE -> "zh"
}
