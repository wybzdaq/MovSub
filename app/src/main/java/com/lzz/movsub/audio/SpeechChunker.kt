package com.lzz.movsub.audio

import kotlin.math.roundToInt

class SpeechChunker(
    private val chunkMillis: Int = 3_000,
    private val silenceThresholdDbfs: Float = -45f,
    private val minSpeechFrames: Int = 3,
    private val minAverageDbfs: Float = -38f
) {
    private val samples = ArrayList<Short>()
    private var chunkStartMillis: Long = 0L
    private var speechFrameCount = 0
    private var dbfsSum = 0f
    private var frameCount = 0

    fun accept(frame: PcmAudioFrame, sourceName: String): ChunkerResult {
        if (chunkStartMillis == 0L) {
            chunkStartMillis = frame.timestampMillis
        }

        val dbfs = AudioLevelMeter.dbfs(frame.samples)
        frameCount += 1
        dbfsSum += dbfs
        if (dbfs > silenceThresholdDbfs) {
            speechFrameCount += 1
        }

        for (sample in frame.samples) {
            samples.add(sample)
        }

        val targetSamples = (frame.sampleRate * chunkMillis / 1_000f).roundToInt()
        if (samples.size < targetSamples) {
            return ChunkerResult.Buffering(dbfs, samples.size, targetSamples)
        }

        val averageDbfs = if (frameCount == 0) -120f else dbfsSum / frameCount
        val chunkSamples = ShortArray(samples.size)
        for (index in samples.indices) {
            chunkSamples[index] = samples[index]
        }

        val result = if (speechFrameCount >= minSpeechFrames && averageDbfs >= minAverageDbfs) {
            ChunkerResult.Ready(
                SpeechChunk(
                    samples = chunkSamples,
                    sampleRate = frame.sampleRate,
                    startedAtMillis = chunkStartMillis,
                    endedAtMillis = frame.timestampMillis,
                    averageDbfs = averageDbfs,
                    sourceName = sourceName
                )
            )
        } else {
            ChunkerResult.Silence(averageDbfs)
        }

        reset()
        return result
    }

    fun reset() {
        samples.clear()
        chunkStartMillis = 0L
        speechFrameCount = 0
        dbfsSum = 0f
        frameCount = 0
    }
}

sealed interface ChunkerResult {
    data class Buffering(
        val dbfs: Float,
        val bufferedSamples: Int,
        val targetSamples: Int
    ) : ChunkerResult

    data class Ready(val chunk: SpeechChunk) : ChunkerResult
    data class Silence(val averageDbfs: Float) : ChunkerResult
}
