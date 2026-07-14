package com.lzz.movsub.audio

data class PcmAudioFrame(
    val samples: ShortArray,
    val sampleRate: Int,
    val channelCount: Int,
    val timestampMillis: Long = System.currentTimeMillis()
)
