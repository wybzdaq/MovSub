package com.lzz.movsub.speech

import com.lzz.movsub.session.SourceLanguage

object DetectedLanguageMapper {
    fun fromSherpa(value: String): SourceLanguage? {
        val normalized = value.trim().lowercase().removePrefix("<|").removeSuffix("|>")
        return when (normalized) {
            "ja", "jpn", "japanese" -> SourceLanguage.JAPANESE
            "en", "eng", "english" -> SourceLanguage.ENGLISH
            "zh", "zho", "cmn", "chinese", "mandarin" -> SourceLanguage.CHINESE
            else -> null
        }
    }
}
