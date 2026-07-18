package com.lzz.movsub.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RollingAudioWindowTest {
    @Test
    fun firstHalfSecondProducesFiveSecondLeftPaddedSnapshot() {
        val window = RollingAudioWindow(sampleRate = 16_000, windowMs = 5_000, stepMs = 500)

        val snapshots = window.append(frame(value = 7, sampleCount = 8_000, timestampMs = 500L))

        assertEquals(1, snapshots.size)
        assertEquals(80_000, snapshots.single().samples.size)
        assertTrue(snapshots.single().samples.take(72_000).all { it == 0.toShort() })
        assertTrue(snapshots.single().samples.takeLast(8_000).all { it == 7.toShort() })
        assertEquals(500L, snapshots.single().capturedAtMs)
    }

    @Test
    fun largeFrameEmitsOneSnapshotPerStepInsteadOfDroppingCadence() {
        val window = RollingAudioWindow(sampleRate = 16_000, windowMs = 5_000, stepMs = 500)

        val snapshots = window.append(frame(value = 4, sampleCount = 16_000, timestampMs = 1_000L))

        assertEquals(2, snapshots.size)
        assertEquals(8_000, snapshots[0].realSampleCount)
        assertEquals(16_000, snapshots[1].realSampleCount)
    }

    @Test
    fun windowKeepsOnlyTheMostRecentFiveSeconds() {
        val window = RollingAudioWindow(sampleRate = 16_000, windowMs = 5_000, stepMs = 500)
        repeat(10) { index ->
            window.append(frame(value = (index + 1).toShort(), sampleCount = 8_000, timestampMs = (index + 1) * 500L))
        }

        val latest = window.append(frame(value = 11, sampleCount = 8_000, timestampMs = 5_500L)).single()

        assertTrue(latest.samples.take(8_000).all { it == 2.toShort() })
        assertTrue(latest.samples.takeLast(8_000).all { it == 11.toShort() })
        assertEquals(80_000, latest.realSampleCount)
    }

    @Test
    fun resetDropsBufferedAudioAndCadence() {
        val window = RollingAudioWindow(sampleRate = 16_000, windowMs = 5_000, stepMs = 500)
        window.append(frame(value = 9, sampleCount = 8_000, timestampMs = 500L))

        window.reset()
        val noSnapshot = window.append(frame(value = 3, sampleCount = 4_000, timestampMs = 750L))
        val snapshot = window.append(frame(value = 3, sampleCount = 4_000, timestampMs = 1_000L)).single()

        assertTrue(noSnapshot.isEmpty())
        assertEquals(8_000, snapshot.realSampleCount)
        assertTrue(snapshot.samples.takeLast(8_000).all { it == 3.toShort() })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnexpectedSampleRate() {
        val window = RollingAudioWindow(sampleRate = 16_000, windowMs = 5_000, stepMs = 500)

        window.append(PcmAudioFrame(ShortArray(8_000), sampleRate = 48_000, channelCount = 1))
    }

    private fun frame(
        value: Short,
        sampleCount: Int,
        timestampMs: Long
    ) = PcmAudioFrame(
        samples = ShortArray(sampleCount) { value },
        sampleRate = 16_000,
        channelCount = 1,
        timestampMillis = timestampMs
    )
}
