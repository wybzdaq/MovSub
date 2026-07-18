package com.lzz.movsub.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

class MicCaptureSource(
    private val context: Context,
    override val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    override val channelCount: Int = DEFAULT_CHANNEL_COUNT
) : AudioCaptureSource {
    override val name: String = "麦克风"

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private val running = AtomicBoolean(false)

    override fun start(onFrame: (PcmAudioFrame) -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("麦克风权限未授予")
        }
        if (running.getAndSet(true)) return

        val channelMask = AudioFormat.CHANNEL_IN_MONO
        val minBufferSize = AudioRecord.getMinBufferSize(
            sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = (minBufferSize * 2).coerceAtLeast(sampleRate)
        Log.d("MovSubDebug", "mic_capture_config sampleRate=$sampleRate minBufferSize=$minBufferSize bufferSize=$bufferSize")

        audioRecord = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .build()
            .also { it.startRecording() }

        captureThread = Thread({ readLoop(bufferSize, onFrame) }, "MicCaptureSource").apply {
            start()
        }
    }

    override fun stop() {
        running.set(false)
        captureThread?.interrupt()
        captureThread = null
        audioRecord?.runCatching {
            stop()
            release()
        }
        audioRecord = null
    }

    private fun readLoop(bufferSize: Int, onFrame: (PcmAudioFrame) -> Unit) {
        val record = audioRecord ?: return
        val buffer = ShortArray(bufferSize / BYTES_PER_SAMPLE)

        while (running.get()) {
            val read = record.read(buffer, 0, buffer.size)
            if (read <= 0) {
                Log.d("MovSubDebug", "mic_read read=$read")
            }
            if (read > 0) {
                onFrame(
                    PcmAudioFrame(
                        samples = buffer.copyOf(read),
                        sampleRate = sampleRate,
                        channelCount = channelCount
                    )
                )
            }
        }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 16_000
        const val DEFAULT_CHANNEL_COUNT = 1
        private const val BYTES_PER_SAMPLE = 2
    }
}
