package com.lzz.movsub.audio

interface AudioCaptureSource {
    val name: String
    val sampleRate: Int
    val channelCount: Int

    fun start(onFrame: (PcmAudioFrame) -> Unit)
    fun stop()
}
