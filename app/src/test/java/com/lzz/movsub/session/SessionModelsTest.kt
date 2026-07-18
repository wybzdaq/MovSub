package com.lzz.movsub.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionModelsTest {
    @Test
    fun sourceLanguagesUseStableModelPackCodes() {
        assertEquals("ja", SourceLanguage.JAPANESE.code)
        assertEquals("en", SourceLanguage.ENGLISH.code)
        assertEquals(SourceLanguage.JAPANESE, SourceLanguage.fromCode("JA"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsupportedLanguageCodeIsRejected() {
        SourceLanguage.fromCode("auto")
    }

    @Test
    fun listeningAndPausedStatesPreserveTheLastSubtitleFrame() {
        val frame = SubtitleFrame(
            originalText = "始めます",
            translatedText = "现在开始",
            originalIsStable = true,
            updatedAtMs = 123L
        )

        val listening = SubtitleSessionState.Listening(
            language = SourceLanguage.JAPANESE,
            source = AudioSourceKind.PLAYBACK,
            subtitle = frame
        )
        val paused = SubtitleSessionState.Paused(
            language = listening.language,
            source = listening.source,
            subtitle = listening.subtitle
        )

        assertEquals(frame, paused.subtitle)
        assertTrue(paused.subtitle.originalIsStable)
        assertFalse(SubtitleFrame.EMPTY.originalIsStable)
    }
}
