package com.lzz.movsub.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

class PlaybackCaptureSource(
    private val context: Context,
    private val mediaProjection: MediaProjection,
    override val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    override val channelCount: Int = DEFAULT_CHANNEL_COUNT
) : AudioCaptureSource {
    override val name: String = "系统内音频"

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private val running = AtomicBoolean(false)

    override fun start(onFrame: (PcmAudioFrame) -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("系统内音采集需要录音权限")
        }
        if (running.getAndSet(true)) return

        val channelMask = AudioFormat.CHANNEL_IN_MONO
        val minBufferSize = AudioRecord.getMinBufferSize(
            sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = (minBufferSize * 2).coerceAtLeast(sampleRate)
        Log.d("MovSubDebug", "playback_capture_config sampleRate=$sampleRate minBufferSize=$minBufferSize bufferSize=$bufferSize")

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()

        val builtRecord = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setAudioPlaybackCaptureConfig(captureConfig)
            .build()

        if (builtRecord.state != AudioRecord.STATE_INITIALIZED) {
            running.set(false)
            builtRecord.release()
            throw IllegalStateException("Playback AudioRecord 初始化失败")
        }

        builtRecord.startRecording()
        Log.d("MovSubDebug", "playback_capture_state state=${builtRecord.state} recordingState=${builtRecord.recordingState}")
        if (builtRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            running.set(false)
            builtRecord.release()
            throw IllegalStateException("Playback AudioRecord 未进入录音状态")
        }
        audioRecord = builtRecord

        captureThread = Thread({ readLoop(bufferSize, onFrame) }, "PlaybackCaptureSource").apply {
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
        var readLogCount = 0

        while (running.get()) {
            val read = record.read(buffer, 0, buffer.size)
            if (read <= 0) {
                Log.d("MovSubDebug", "playback_read read=$read")
            }
            if (read > 0) {
                if (readLogCount < 20) {
                    val dbfs = AudioLevelMeter.dbfs(buffer, read)
                    Log.d("MovSubDebug", "playback_read read=$read dbfs=${"%.1f".format(dbfs)}")
                    readLogCount += 1
                }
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
