package com.lzz.movsub.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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
    private var resizeStartX = 0f
    private var resizeStartY = 0f
    private var resizeStartScale = 1f
    private var overlayScale = 1f
    private var baseAlpha = 0.78f
    private var isPaused = false
    private var mediaProjection: MediaProjection? = null
    private var captureSource: AudioCaptureSource? = null
    private var originalSubtitleText: TextView? = null
    private var translatedSubtitleText: TextView? = null
    private var statusText: TextView? = null
    private var sourceBadgeText: TextView? = null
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
        sourceBadgeText = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showOverlay() {
        if (overlayView != null) return

        val dragHandle = View(this).apply {
            background = roundedDrawable(0x33FFFFFF, dp(8).toFloat())
            setOnTouchListener { _, event -> handleDrag(event) }
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
        }

        statusText = pillText("● 识别中", 0xFF4CAF82.toInt(), 0x264CAF82)
        sourceBadgeText = pillText("内录", 0xFFF4A68A.toInt(), 0x26E8734A)
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnTouchListener { _, event -> handleDrag(event) }
            addView(statusText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(sourceBadgeText)
        }

        val originalText = TextView(this).apply {
            text = "Listening..."
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0x99FFFFFF.toInt())
        }
        originalSubtitleText = originalText

        val translatedText = TextView(this).apply {
            text = "正在识别语音内容，字幕将实时显示在这里..."
            textSize = 21f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.12f)
            setTextColor(Color.WHITE)
            setShadowLayer(8f, 0f, 1f, 0xAA000000.toInt())
        }
        translatedSubtitleText = translatedText

        val pauseButton = circleButton("暂停", false) {
            isPaused = !isPaused
            (it as Button).text = if (isPaused) "继续" else "暂停"
            updateOriginalSubtitle(if (isPaused) "Paused" else "Listening...")
            updateTranslatedSubtitle(if (isPaused) "已暂停" else "正在识别语音内容，字幕将实时显示在这里...")
        }

        val playbackButton = circleButton("内录", true) { startPlaybackCapture() }
        val micButton = circleButton("麦克风", false) { startMicCapture() }
        val closeButton = circleButton("关闭", false) { stopSelf() }

        val opacityBar = SeekBar(this).apply {
            max = 90
            progress = 78
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    baseAlpha = (progress.coerceAtLeast(35)) / 100f
                    if (fromUser) setOverlayActive(true) else overlayView?.alpha = baseAlpha
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    setOverlayActive(true)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    setOverlayActive(false)
                }
            })
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(pauseButton)
            addView(playbackButton)
            addView(micButton)
            addView(closeButton)
        }

        val resizeHandle = TextView(this).apply {
            text = "◢"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0x99FFFFFF.toInt())
            setPadding(dp(10), dp(4), dp(2), 0)
            setOnTouchListener { _, event -> handleResize(event) }
        }

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(14))
            background = roundedDrawable(0xD9000000.toInt(), dp(20).toFloat(), 0x14FFFFFF, dp(1))
            alpha = 0.78f
            addView(dragHandle)
            addView(statusRow)
            addView(divider())
            addView(originalText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            })
            addView(translatedText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(14)
            })
            addView(divider())
            addView(opacityBar)
            addView(divider())
            addView(controls)
            addView(resizeHandle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END
            })
            setOnTouchListener { _, event -> handleDrag(event) }
        }

        layoutParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(24)
        }

        windowManager.addView(overlayView, layoutParams)
        applyOverlayScale(overlayScale)
    }

    private fun applyOverlayScale(scale: Float) {
        overlayScale = scale.coerceIn(0.6f, 1.4f)
        overlayView?.apply {
            pivotX = width / 2f
            pivotY = height.toFloat()
            scaleX = overlayScale
            scaleY = overlayScale
        }
    }

    private fun setOverlayActive(active: Boolean) {
        overlayView?.alpha = if (active) 0.96f else baseAlpha
    }

    private fun handleResize(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                resizeStartX = event.rawX
                resizeStartY = event.rawY
                resizeStartScale = overlayScale
                setOverlayActive(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val deltaX = event.rawX - resizeStartX
                val deltaY = resizeStartY - event.rawY
                val delta = (deltaX + deltaY) / dp(260).toFloat()
                applyOverlayScale(resizeStartScale + delta)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                setOverlayActive(false)
                return true
            }
        }
        return false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun roundedDrawable(
        color: Int,
        radius: Float,
        strokeColor: Int? = null,
        strokeWidth: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radius
            if (strokeColor != null && strokeWidth > 0) {
                setStroke(strokeWidth, strokeColor)
            }
        }
    }

    private fun pillText(text: String, textColor: Int, backgroundColor: Int): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(textColor)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedDrawable(backgroundColor, dp(999).toFloat())
        }
    }

    private fun circleButton(text: String, selected: Boolean, onClick: (View) -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            minWidth = dp(64)
            minHeight = dp(34)
            setPadding(dp(10), 0, dp(10), 0)
            setTextColor(if (selected) Color.WHITE else 0xCCFFFFFF.toInt())
            background = roundedDrawable(
                if (selected) 0xFFE8734A.toInt() else 0x22FFFFFF,
                dp(999).toFloat(),
                if (selected) null else 0x22FFFFFF,
                dp(1)
            )
            setOnClickListener(onClick)
        }
    }

    private fun divider(): View {
        return View(this).apply {
            background = roundedDrawable(0x14FFFFFF, dp(1).toFloat())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(10)
            }
        }
    }

    private fun handleDrag(event: MotionEvent): Boolean {
        val params = layoutParams ?: return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                lastWindowX = params.x
                lastWindowY = params.y
                setOverlayActive(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val maxX = resources.displayMetrics.widthPixels / 2
                val maxY = resources.displayMetrics.heightPixels - dp(80)
                params.x = (lastWindowX + (event.rawX - lastTouchX).toInt()).coerceIn(-maxX, maxX)
                params.y = (lastWindowY + (lastTouchY - event.rawY).toInt()).coerceIn(0, maxY)
                overlayView?.let { windowManager.updateViewLayout(it, params) }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                setOverlayActive(false)
                return true
            }
        }
        return false
    }

    private fun loadDefaultWhisperModel() {
        modelManager.installBundledModelsIfNeeded()
        val modelFiles = modelManager.getInstalledModelFiles()
        if (modelFiles.isEmpty()) {
            updateOriginalSubtitle("内置 whisper 模型安装失败，请检查 assets 中的 ggml 模型文件")
            updateAudioStatus("识别模型未加载")
            return
        }

        val loadedModel = modelFiles.firstOrNull { modelFile ->
            whisperEngine.loadModel(modelFile)
        }

        if (loadedModel != null) {
            updateAudioStatus("识别模型已加载：${loadedModel.name}")
        } else {
            updateOriginalSubtitle("模型加载失败：已尝试 ${modelFiles.joinToString { it.name }}")
            updateAudioStatus("识别模型加载失败")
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
        updateSourceBadge(source.name)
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

    private fun updateSourceBadge(sourceName: String) {
        mainHandler.post {
            sourceBadgeText?.text = sourceName
            sourceBadgeText?.setTextColor(
                if (sourceName.contains("麦克风")) 0xFF90CAF9.toInt() else 0xFFF4A68A.toInt()
            )
            sourceBadgeText?.background = roundedDrawable(
                if (sourceName.contains("麦克风")) 0x263F8CFF else 0x26E8734A,
                dp(999).toFloat()
            )
        }
    }

    private fun updateAudioStatus(text: String) {
        mainHandler.post {
            statusText?.text = text
        }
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
