package com.lzz.movsub.translate

interface TranslationEngine {
    fun translate(
        text: String,
        sourceLanguage: String? = null,
        targetLanguage: String = "zh"
    ): TranslationResult
}

data class TranslationResult(
    val originalText: String,
    val translatedText: String,
    val sourceLanguage: String?,
    val targetLanguage: String,
    val engineName: String
)
