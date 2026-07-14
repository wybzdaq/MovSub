package com.lzz.movsub.translate

class OfflineTranslationEngine : TranslationEngine {
    override fun translate(
        text: String,
        sourceLanguage: String?,
        targetLanguage: String
    ): TranslationResult {
        val normalized = text.trim()
        val translated = when {
            normalized.isBlank() -> ""
            isLikelyChinese(normalized) -> normalized
            else -> "[离线翻译待接入] $normalized"
        }

        return TranslationResult(
            originalText = text,
            translatedText = translated,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            engineName = ENGINE_NAME
        )
    }

    private fun isLikelyChinese(text: String): Boolean {
        return text.any { it.code in 0x4E00..0x9FFF }
    }

    companion object {
        const val ENGINE_NAME = "offline-placeholder"
    }
}
