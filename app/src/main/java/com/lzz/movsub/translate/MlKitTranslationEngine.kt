package com.lzz.movsub.translate

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MlKitTranslationEngine(
    private val fallback: TranslationEngine = OfflineTranslationEngine()
) : TranslationEngine {
    override fun translate(
        text: String,
        sourceLanguage: String?,
        targetLanguage: String
    ): TranslationResult {
        val normalized = text.trim()
        if (normalized.isBlank()) {
            return TranslationResult(text, "", sourceLanguage, targetLanguage, ENGINE_NAME)
        }

        val source = mapSourceLanguage(sourceLanguage, normalized)
        val target = TranslateLanguage.CHINESE
        if (source == target) {
            return TranslationResult(text, normalized, sourceLanguage, targetLanguage, ENGINE_NAME)
        }

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(target)
            .build()
        val translator = Translation.getClient(options)
        val conditions = DownloadConditions.Builder().build()

        var translatedText: String? = null
        var error: Exception? = null
        val latch = CountDownLatch(1)

        translator.downloadModelIfNeeded(conditions)
            .continueWithTask { translator.translate(normalized) }
            .addOnSuccessListener { result ->
                translatedText = result
                latch.countDown()
            }
            .addOnFailureListener { exception ->
                error = exception
                latch.countDown()
            }

        val completed = latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        translator.close()

        return if (completed && translatedText != null) {
            TranslationResult(
                originalText = text,
                translatedText = translatedText.orEmpty(),
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                engineName = ENGINE_NAME
            )
        } else {
            fallback.translate(
                text = if (error == null) text else "$text\n[ML Kit 翻译失败：${error?.message}]",
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage
            )
        }
    }

    private fun mapSourceLanguage(language: String?, text: String): String {
        return when (language?.lowercase()) {
            "zh", "zh-cn", "chinese" -> TranslateLanguage.CHINESE
            "ja", "jp", "japanese" -> TranslateLanguage.JAPANESE
            "en", "english", "unknown", "auto", null -> detectEnglishOrJapanese(text)
            else -> detectEnglishOrJapanese(text)
        }
    }

    private fun detectEnglishOrJapanese(text: String): String {
        return if (text.any { it.code in 0x3040..0x30FF || it.code in 0x31F0..0x31FF }) {
            TranslateLanguage.JAPANESE
        } else {
            TranslateLanguage.ENGLISH
        }
    }

    companion object {
        private const val ENGINE_NAME = "mlkit-translation"
        private const val TIMEOUT_SECONDS = 30L
    }
}
