package com.lzz.movsub.audio

data class AudioSnapshot(
    val samples: ShortArray,
    val sampleRate: Int,
    val capturedAtMs: Long,
    val realSampleCount: Int
)

class RollingAudioWindow(
    private val sampleRate: Int = 16_000,
    windowMs: Int = 5_000,
    stepMs: Int = 500
) {
    private val windowSamples = millisToSamples(windowMs)
    private val stepSamples = millisToSamples(stepMs)
    private val ring = ShortArray(windowSamples)

    private var writeIndex = 0
    private var bufferedSamples = 0
    private var samplesSinceSnapshot = 0

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(windowMs > 0) { "windowMs must be positive" }
        require(stepMs > 0 && stepMs <= windowMs) { "stepMs must be within the window" }
        require(windowMs.toLong() * sampleRate % 1_000L == 0L) { "windowMs must align to samples" }
        require(stepMs.toLong() * sampleRate % 1_000L == 0L) { "stepMs must align to samples" }
    }

    fun append(frame: PcmAudioFrame): List<AudioSnapshot> {
        require(frame.sampleRate == sampleRate) {
            "Expected $sampleRate Hz PCM, got ${frame.sampleRate} Hz"
        }
        require(frame.channelCount == 1) { "RollingAudioWindow accepts mono PCM only" }
        if (frame.samples.isEmpty()) return emptyList()

        val snapshots = ArrayList<AudioSnapshot>(frame.samples.size / stepSamples + 1)
        frame.samples.forEachIndexed { index, sample ->
            ring[writeIndex] = sample
            writeIndex = (writeIndex + 1) % windowSamples
            bufferedSamples = (bufferedSamples + 1).coerceAtMost(windowSamples)
            samplesSinceSnapshot += 1

            if (samplesSinceSnapshot == stepSamples) {
                samplesSinceSnapshot = 0
                val remainingSamples = frame.samples.size - index - 1
                val remainingMs = remainingSamples * 1_000L / sampleRate
                snapshots += snapshot(frame.timestampMillis - remainingMs)
            }
        }
        return snapshots
    }

    fun reset() {
        ring.fill(0)
        writeIndex = 0
        bufferedSamples = 0
        samplesSinceSnapshot = 0
    }

    private fun snapshot(capturedAtMs: Long): AudioSnapshot {
        val output = ShortArray(windowSamples)
        val outputOffset = windowSamples - bufferedSamples
        val oldestIndex = if (bufferedSamples == windowSamples) writeIndex else 0
        repeat(bufferedSamples) { offset ->
            output[outputOffset + offset] = ring[(oldestIndex + offset) % windowSamples]
        }
        return AudioSnapshot(
            samples = output,
            sampleRate = sampleRate,
            capturedAtMs = capturedAtMs,
            realSampleCount = bufferedSamples
        )
    }

    private fun millisToSamples(milliseconds: Int): Int {
        return (milliseconds.toLong() * sampleRate / 1_000L).toInt()
    }
}
