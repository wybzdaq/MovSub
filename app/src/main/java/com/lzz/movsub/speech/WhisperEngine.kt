package com.lzz.movsub.speech

import android.util.Log
import com.lzz.movsub.audio.SpeechChunk
import java.io.File

class WhisperEngine(
    private val native: WhisperNative = WhisperNative()
) {
    fun loadModel(modelFile: File): Boolean {
        if (!modelFile.exists()) {
            Log.d("MovSubDebug", "whisper_load_missing path=${modelFile.absolutePath}")
            return false
        }
        val loaded = native.loadModel(modelFile.absolutePath)
        Log.d("MovSubDebug", "whisper_load path=${modelFile.absolutePath} size=${modelFile.length()} loaded=$loaded")
        return loaded
    }

    fun releaseModel() {
        native.releaseModel()
    }

    fun isAvailable(): Boolean = native.isAvailable()

    fun transcribe(chunk: SpeechChunk): TranscriptionResult {
        Log.d("MovSubDebug", "whisper_transcribe_start samples=${chunk.samples.size} sampleRate=${chunk.sampleRate} duration=${chunk.durationMillis}")
        val payload = native.transcribe(chunk.samples, chunk.sampleRate).trim()
        Log.d("MovSubDebug", "whisper_transcribe_payload length=${payload.length} firstLine=${payload.lineSequence().firstOrNull()}")
        val lines = payload.lines()
        val firstLine = lines.firstOrNull().orEmpty()
        val firstLineIsLanguage = firstLine.matches(Regex("[a-z]{2,3}|unknown"))
        val language = "ja"
        val text = if (firstLineIsLanguage) lines.drop(1).joinToString("\n").trim() else payload
        Log.d("MovSubDebug", "whisper_transcribe_parsed language=$language textLength=${text.length} text=${text.take(120)}")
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
