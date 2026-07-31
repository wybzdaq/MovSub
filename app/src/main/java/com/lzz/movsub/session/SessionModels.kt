package com.lzz.movsub.session

enum class SourceLanguage(val code: String) {
    AUTO("auto"),
    JAPANESE("ja"),
    ENGLISH("en"),
    CHINESE("zh");

    companion object {
        fun fromCode(code: String): SourceLanguage {
            return entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("Unsupported source language: $code")
        }
    }
}

enum class ModelRuntimePreference {
    AUTO,
    QUALCOMM_QNN,
    CPU
}

enum class AudioSourceKind {
    PLAYBACK,
    MICROPHONE
}

data class SubtitleFrame(
    val originalText: String,
    val translatedText: String,
    val originalIsStable: Boolean,
    val updatedAtMs: Long
) {
    companion object {
        val EMPTY = SubtitleFrame(
            originalText = "",
            translatedText = "",
            originalIsStable = false,
            updatedAtMs = 0L
        )
    }
}

sealed interface SubtitleSessionState {
    data object Idle : SubtitleSessionState

    data class Starting(
        val language: SourceLanguage,
        val source: AudioSourceKind
    ) : SubtitleSessionState

    data class Listening(
        val language: SourceLanguage,
        val source: AudioSourceKind,
        val subtitle: SubtitleFrame = SubtitleFrame.EMPTY
    ) : SubtitleSessionState

    data class Paused(
        val language: SourceLanguage,
        val source: AudioSourceKind,
        val subtitle: SubtitleFrame
    ) : SubtitleSessionState

    data class SwitchingLanguage(
        val from: SourceLanguage,
        val to: SourceLanguage,
        val source: AudioSourceKind,
        val subtitle: SubtitleFrame
    ) : SubtitleSessionState

    data class CaptureBlocked(
        val language: SourceLanguage,
        val message: String,
        val subtitle: SubtitleFrame,
        val microphoneFallbackAvailable: Boolean
    ) : SubtitleSessionState

    data class Error(
        val language: SourceLanguage?,
        val message: String,
        val recoverable: Boolean
    ) : SubtitleSessionState

    data object Stopped : SubtitleSessionState
}
