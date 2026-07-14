package com.lzz.movsub.speech

import com.lzz.movsub.audio.SpeechChunk
import java.io.File

class WhisperEngine(
    private val native: WhisperNative = WhisperNative()
) {
    fun loadModel(modelFile: File): Boolean {
        if (!modelFile.exists()) return false
        return native.loadModel(modelFile.absolutePath)
    }

    fun releaseModel() {
        native.releaseModel()
    }

    fun isAvailable(): Boolean = native.isAvailable()

    fun transcribe(chunk: SpeechChunk): TranscriptionResult {
        val payload = native.transcribe(chunk.samples, chunk.sampleRate).trim()
        val lines = payload.lines()
        val firstLine = lines.firstOrNull().orEmpty()
        val hasLanguagePrefix = lines.size > 1 && firstLine.matches(Regex("[a-z]{2,3}|unknown"))
        val language = if (hasLanguagePrefix) firstLine else "unknown"
        val text = if (hasLanguagePrefix) lines.drop(1).joinToString("\n").trim() else payload
        return TranscriptionResult(
            text = text,
            language = language,
            sourceName = chunk.sourceName,
            durationMillis = chunk.durationMillis
        )
    }
}

data class TranscriptionResult(
    val text: String,
    val language: String,
    val sourceName: String,
    val durationMillis: Long
)
