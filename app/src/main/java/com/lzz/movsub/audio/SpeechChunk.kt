package com.lzz.movsub.audio

data class SpeechChunk(
    val samples: ShortArray,
    val sampleRate: Int,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val averageDbfs: Float,
    val sourceName: String
) {
    val durationMillis: Long = endedAtMillis - startedAtMillis
}
