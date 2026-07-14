package com.lzz.movsub.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lzz.movsub.R
import com.lzz.movsub.audio.AudioCaptureSource
import com.lzz.movsub.audio.ChunkerResult
import com.lzz.movsub.audio.MicCaptureSource
import com.lzz.movsub.audio.PlaybackCaptureSource
import com.lzz.movsub.audio.SpeechChunk
import com.lzz.movsub.audio.SpeechChunker
import com.lzz.movsub.model.ModelManager
import com.lzz.movsub.model.ModelStatus
import com.lzz.movsub.speech.WhisperEngine
import com.lzz.movsub.translate.MlKitTranslationEngine

class FloatingSubtitleService : Service() {
    private lateinit var windowManager: WindowManager
    private var overlayView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastWindowX = 0
    private var lastWindowY = 0
    private var isPaused = false
    private var mediaProjection: MediaProjection? = null
    private var captureSource: AudioCaptureSource? = null
    private var originalSubtitleText: TextView? = null
    private var translatedSubtitleText: TextView? = null
    private var statusText: TextView? = null
    private val chunker = SpeechChunker()
    private val whisperEngine = WhisperEngine()
    private val translationEngine = MlKitTranslationEngine()
    private val modelManager by lazy { ModelManager(this) }
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }

        if (resultCode != 0 && data != null) {
            startForeground(NOTIFICATION_ID, createNotification())
            val projectionManager = getSystemService(MediaProjectionManager::class.java)
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)
            showOverlay()
            loadDefaultWhisperModel()
            startPlaybackCapture()
        } else {
            stopSelf()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        stopCapture()
        whisperEngine.releaseModel()
        mediaProjection?.stop()
        mediaProjection = null
        overlayView?.let { windowManager.removeView(it) }
        overlayView = null
        originalSubtitleText = null
        translatedSubtitleText = null
        statusText = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showOverlay() {
        if (overlayView != null) return

        val originalText = TextView(this).apply {
            text = "Original subtitle will appear here."
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
        }
        originalSubtitleText = originalText

        val translatedText = TextView(this).apply {
            text = "中文字幕将在这里显示。"
            textSize = 17f
            setTextColor(0xFFFFFFFF.toInt())
        }
        translatedSubtitleText = translatedText

        statusText = TextView(this).apply {
            text = "音频：准备采集"
            textSize = 13f
            setTextColor(0xFFBDBDBD.toInt())
        }

        val pauseButton = Button(this).apply {
            text = "暂停"
            setOnClickListener {
                isPaused = !isPaused
                text = if (isPaused) "继续" else "暂停"
                originalText.text = if (isPaused) "已暂停识别" else "Original subtitle will appear here."
                translatedText.text = if (isPaused) "已暂停" else "中文字幕将在这里显示。"
            }
        }

        val closeButton = Button(this).apply {
            text = "关闭"
            setOnClickListener { stopSelf() }
        }

        val micButton = Button(this).apply {
            text = "麦克风"
            setOnClickListener { startMicCapture() }
        }

        val playbackButton = Button(this).apply {
            text = "内录"
            setOnClickListener { startPlaybackCapture() }
        }

        val opacityBar = SeekBar(this).apply {
            max = 90
            progress = 70
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    overlayView?.alpha = (progress.coerceAtLeast(20)) / 100f
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pauseButton)
            addView(playbackButton)
            addView(micButton)
            addView(closeButton)
        }

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            setBackgroundColor(0xCC111111.toInt())
            alpha = 0.7f
            addView(originalText)
            addView(translatedText)
            addView(statusText)
            addView(opacityBar)
            addView(controls)
            setOnTouchListener { _, event -> handleDrag(event) }
        }

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 80
            y = 240
        }

        windowManager.addView(overlayView, layoutParams)
    }

    private fun handleDrag(event: MotionEvent): Boolean {
        val params = layoutParams ?: return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                lastWindowX = params.x
                lastWindowY = params.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                params.x = lastWindowX + (event.rawX - lastTouchX).toInt()
                params.y = lastWindowY + (event.rawY - lastTouchY).toInt()
                overlayView?.let { windowManager.updateViewLayout(it, params) }
                return true
            }
        }
        return false
    }

    private fun loadDefaultWhisperModel() {
        when (val status = modelManager.getModelStatus()) {
            is ModelStatus.Ready -> {
                val loaded = whisperEngine.loadModel(modelManager.defaultModelFile)
                if (loaded) {
                    updateAudioStatus("识别模型已加载：${modelManager.defaultModelFile.name}")
                } else {
                    updateOriginalSubtitle("模型加载失败：${status.path}")
                    updateAudioStatus("识别模型加载失败")
                }
            }
            is ModelStatus.Missing -> {
                updateOriginalSubtitle("请先在主界面导入 whisper 模型：${status.expectedPath}")
                updateAudioStatus("识别模型未加载")
            }
        }
    }

    private fun startPlaybackCapture() {
        val projection = mediaProjection ?: run {
            updateAudioStatus("音频：没有系统内录授权")
            return
        }
        startCapture(PlaybackCaptureSource(projection))
    }

    private fun startMicCapture() {
        startCapture(MicCaptureSource())
    }

    private fun startCapture(source: AudioCaptureSource) {
        stopCapture()
        captureSource = source
        updateAudioStatus("音频：${source.name} 启动中")
        runCatching {
            source.start { frame ->
                if (isPaused) return@start
                when (val result = chunker.accept(frame, source.name)) {
                    is ChunkerResult.Buffering -> {
                        val progress = result.bufferedSamples * 100 / result.targetSamples
                        updateAudioStatus("音频：${source.name} ${"%.1f".format(result.dbfs)} dBFS 缓冲 $progress%")
                    }
                    is ChunkerResult.Ready -> {
                        updateAudioStatus(
                            "音频：${source.name} 已生成 ${result.chunk.durationMillis}ms 语音片段，识别中"
                        )
                        transcribeChunk(result.chunk)
                    }
                    is ChunkerResult.Silence -> {
                        updateAudioStatus("音频：${source.name} 静音片段 ${"%.1f".format(result.averageDbfs)} dBFS")
                    }
                }
            }
        }.onFailure {
            updateAudioStatus("音频：${source.name} 启动失败，已尝试麦克风")
            if (source !is MicCaptureSource) startMicCapture()
        }
    }

    private fun stopCapture() {
        captureSource?.stop()
        captureSource = null
        chunker.reset()
    }

    private fun transcribeChunk(chunk: SpeechChunk) {
        Thread({
            runCatching {
                whisperEngine.transcribe(chunk)
            }.onSuccess { result ->
                updateOriginalSubtitle(result.text)
                val translation = translationEngine.translate(
                    text = result.text,
                    sourceLanguage = result.language,
                    targetLanguage = "zh"
                )
                updateTranslatedSubtitle(translation.translatedText)
                updateAudioStatus("识别/翻译：${result.sourceName} ${result.durationMillis}ms ${translation.engineName}")
            }.onFailure {
                updateAudioStatus("识别失败：${it.message ?: "unknown"}")
            }
        }, "WhisperTranscribe").start()
    }

    private fun updateOriginalSubtitle(text: String) {
        mainHandler.post { originalSubtitleText?.text = text }
    }

    private fun updateTranslatedSubtitle(text: String) {
        mainHandler.post { translatedSubtitleText?.text = text }
    }

    private fun updateAudioStatus(text: String) {
        mainHandler.post { statusText?.text = text }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "字幕悬浮窗",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("MovSub Helper 正在运行")
            .setContentText("字幕悬浮窗已开启")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "floating_subtitle"
        private const val NOTIFICATION_ID = 100
        private const val ACTION_STOP = "com.lzz.movsub.action.STOP_FLOATING_SUBTITLE"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_DATA = "extra_data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, FloatingSubtitleService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingSubtitleService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
