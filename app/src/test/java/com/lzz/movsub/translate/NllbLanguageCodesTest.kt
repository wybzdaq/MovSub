package com.lzz.movsub.translate

import com.lzz.movsub.session.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NllbLanguageCodesTest {
    @Test
    fun mapsJapaneseAndEnglishToNllbCodes() {
        assertEquals("jpn_Jpan", NllbLanguageCodes.forSource(SourceLanguage.JAPANESE))
        assertEquals("eng_Latn", NllbLanguageCodes.forSource(SourceLanguage.ENGLISH))
    }

    @Test
    fun automaticIsNotAConcreteTranslationLanguage() {
        assertThrows(IllegalArgumentException::class.java) {
            NllbLanguageCodes.forSource(SourceLanguage.AUTO)
        }
    }
}
