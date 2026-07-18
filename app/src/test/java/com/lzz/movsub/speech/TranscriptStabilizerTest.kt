package com.lzz.movsub.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TranscriptStabilizerTest {
    @Test
    fun blankSnapshotIsIgnored() {
        val stabilizer = TranscriptStabilizer(requiredMatches = 2)

        assertSame(StabilizedTranscript.Ignored, stabilizer.accept("   ", nowMs = 100L))
    }

    @Test
    fun firstSnapshotIsPublishedAsPartial() {
        val stabilizer = TranscriptStabilizer(requiredMatches = 2)

        assertEquals(
            StabilizedTranscript.Partial("こんにちは", commonPrefix = ""),
            stabilizer.accept("こんにちは", nowMs = 100L)
        )
    }

    @Test
    fun unchangedSnapshotBecomesStableAfterRequiredMatches() {
        val stabilizer = TranscriptStabilizer(requiredMatches = 2)
        stabilizer.accept("こんにちは", nowMs = 100L)

        assertEquals(
            StabilizedTranscript.Stable("こんにちは", stableAtMs = 600L),
            stabilizer.accept("こんにちは", nowMs = 600L)
        )
        assertSame(
            StabilizedTranscript.Ignored,
            stabilizer.accept("こんにちは", nowMs = 1_100L)
        )
    }

    @Test
    fun changedSnapshotExposesCommonPrefixWithoutFinalizing() {
        val stabilizer = TranscriptStabilizer(requiredMatches = 2)
        stabilizer.accept("今日は天気", nowMs = 100L)

        assertEquals(
            StabilizedTranscript.Partial("今日は天気がいい", commonPrefix = "今日は天気"),
            stabilizer.accept("今日は天気がいい", nowMs = 600L)
        )
    }

    @Test
    fun resetRemovesPreviousCandidateAndStableDeduplication() {
        val stabilizer = TranscriptStabilizer(requiredMatches = 2)
        stabilizer.accept("始めます", nowMs = 100L)
        stabilizer.accept("始めます", nowMs = 600L)

        stabilizer.reset()

        assertEquals(
            StabilizedTranscript.Partial("始めます", commonPrefix = ""),
            stabilizer.accept("始めます", nowMs = 1_100L)
        )
    }
}
