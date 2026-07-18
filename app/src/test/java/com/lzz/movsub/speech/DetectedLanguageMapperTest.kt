package com.lzz.movsub.speech

import com.lzz.movsub.session.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetectedLanguageMapperTest {
    @Test
    fun mapsSenseVoiceJapaneseAndEnglishTags() {
        assertEquals(SourceLanguage.JAPANESE, DetectedLanguageMapper.fromSherpa("ja"))
        assertEquals(SourceLanguage.JAPANESE, DetectedLanguageMapper.fromSherpa("<|ja|>"))
        assertEquals(SourceLanguage.ENGLISH, DetectedLanguageMapper.fromSherpa("en"))
        assertEquals(SourceLanguage.ENGLISH, DetectedLanguageMapper.fromSherpa("<|en|>"))
    }

    @Test
    fun rejectsLanguagesOutsideTheProductScope() {
        assertNull(DetectedLanguageMapper.fromSherpa("zh"))
        assertNull(DetectedLanguageMapper.fromSherpa(""))
    }
}
