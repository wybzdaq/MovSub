package com.lzz.movsub.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lzz.movsub.MainActivity
import com.lzz.movsub.audio.AudioCaptureSource
import com.lzz.movsub.audio.AudioLevelMeter
import com.lzz.movsub.audio.MicCaptureSource
import com.lzz.movsub.audio.PlaybackCaptureSource
import com.lzz.movsub.audio.RollingAudioWindow
import com.lzz.movsub.model.ModelPackManager
import com.lzz.movsub.session.ModelRuntimePreference
import com.lzz.movsub.session.SourceLanguage
import com.lzz.movsub.speech.SpeechRecognitionEngine
import com.lzz.movsub.speech.SpeechRecognitionEngineFactory
import com.lzz.movsub.speech.StabilizedTranscript
import com.lzz.movsub.speech.TranscriptStabilizer
import com.lzz.movsub.translate.NllbTranslationEngine
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class FloatingSubtitleService : Service() {
    private lateinit var windows: WindowManager
    private val uiExecutor by lazy { ContextCompat.getMainExecutor(this) }
    private val modelPacks by lazy { ModelPackManager(this) }
    private val asrExecutor = Executors.newSingleThreadExecutor { Thread(it, "MovSub-ASR") }
    private val translationExecutor = Executors.newSingleThreadExecutor { Thread(it, "MovSub-NLLB") }
    private val latestAudio = AtomicReference<com.lzz.movsub.audio.AudioSnapshot?>()
    private val asrScheduled = AtomicBoolean(false)
    private val latestTranslation = AtomicReference<TranslationRequest?>()
    private val translationScheduled = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)
    private val stabilizer = TranscriptStabilizer()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val subtitleBuffer = SubtitleDisplayBuffer()
    private var pendingSubtitleCommit: Runnable? = null

    private var projection: MediaProjection? = null
    private var capture: AudioCaptureSource? = null
    private var recognizer: SpeechRecognitionEngine? = null
    private var translator: NllbTranslationEngine? = null
    private var audioWindow = RollingAudioWindow()
    private var language = SourceLanguage.AUTO
    private var runtimePreference = ModelRuntimePreference.AUTO
    @Volatile private var paused = false
    private var micConfirmationUntil = 0L
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            updateStatus("系统已停止内音采集")
            stopSelf()
        }
    }

    private var subtitleView: View? = null
    private var controllerView: View? = null
    private lateinit var originalText: TextView
    private lateinit var translatedText: TextView
    private lateinit var statusText: TextView
    private lateinit var languageButton: Button
    private lateinit var pauseButton: Button
    private lateinit var micButton: Button

    override fun onCreate() {
        super.onCreate()
        windows = getSystemService(WindowManager::class.java)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (subtitleView != null) return START_STICKY

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = intent.parcelableIntent(EXTRA_DATA)
        language = runCatching {
            SourceLanguage.fromCode(intent?.getStringExtra(EXTRA_LANGUAGE) ?: "auto")
        }.getOrDefault(SourceLanguage.AUTO)
        runtimePreference = runCatching {
            ModelRuntimePreference.valueOf(intent?.getStringExtra(EXTRA_RUNTIME) ?: ModelRuntimePreference.AUTO.name)
        }.getOrDefault(ModelRuntimePreference.AUTO)
        if (resultCode == 0 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, notification("正在准备离线模型"))
        projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(resultCode, data)
        projection?.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
        showWindows()
        initializeSession(language)
        return START_STICKY
    }

    private fun initializeSession(selected: SourceLanguage) {
        val generation = sessionGeneration.incrementAndGet()
        paused = true
        updateStatus("加载 ${selected.displayName} 模型…")
        asrExecutor.execute {
            closeEngines()
            val pack = modelPacks.activePack(selected, runtimePreference)
            if (pack == null) {
                updateStatus("缺少 ${selected.displayName} · ${runtimePreference.label()} 模型包")
                return@execute
            }
            runCatching {
                recognizer = SpeechRecognitionEngineFactory.create(
                    File(applicationInfo.nativeLibraryDir),
                    File(codeCacheDir, "qnn-contexts"),
                    pack,
                    selected
                )
                translator = NllbTranslationEngine.create(pack)
            }.onSuccess {
                if (sessionGeneration.get() != generation) return@onSuccess
                language = selected
                stabilizer.reset()
                subtitleBuffer.reset()
                latestTranslation.set(null)
                pendingSubtitleCommit?.let(mainHandler::removeCallbacks)
                pendingSubtitleCommit = null
                audioWindow = RollingAudioWindow(windowMs = pack.manifest.asr.maxWindowMs)
                paused = false
                uiExecutor.execute {
                    languageButton.text = language.shortLabel()
                }
                updateStatus("内录识别中")
                startPlaybackCapture()
            }.onFailure { updateStatus("模型加载失败：${it.message}") }
        }
    }

    private fun startPlaybackCapture() {
        val currentProjection = projection ?: return
        replaceCapture(PlaybackCaptureSource(this, currentProjection), "内录识别中")
    }

    private fun startMicCapture() {
        replaceCapture(MicCaptureSource(this), "麦克风识别中")
    }

    private fun replaceCapture(source: AudioCaptureSource, readyText: String) {
        sessionGeneration.incrementAndGet()
        capture?.stop()
        audioWindow.reset()
        stabilizer.reset()
        subtitleBuffer.reset()
        latestAudio.set(null)
        latestTranslation.set(null)
        pendingSubtitleCommit?.let(mainHandler::removeCallbacks)
        pendingSubtitleCommit = null
        runCatching { source.start(::onAudioFrame) }
            .onSuccess {
                capture = source
                updateStatus(readyText)
            }
            .onFailure {
                updateStatus("音频采集失败，可确认改用麦克风")
            }
    }

    private fun onAudioFrame(frame: com.lzz.movsub.audio.PcmAudioFrame) {
        if (paused || !AudioLevelMeter.hasSignal(frame.samples)) return
        audioWindow.append(frame).forEach { latestAudio.set(it) }
        scheduleAsr()
    }

    private fun scheduleAsr() {
        if (!asrScheduled.compareAndSet(false, true)) return
        asrExecutor.execute {
            try {
                while (!paused) {
                    val snapshot = latestAudio.getAndSet(null) ?: break
                    val result = recognizer?.recognize(snapshot) ?: break
                    when (val stable = stabilizer.accept(result.text, result.capturedAtMs)) {
                        is StabilizedTranscript.Partial -> previewOriginal(stable.text)
                        is StabilizedTranscript.Stable -> bufferStableSubtitle(stable.text, result.language.resolveForTranslation(stable.text))
                        StabilizedTranscript.Ignored -> Unit
                    }
                }
            } catch (error: Exception) {
                updateStatus("识别失败：${error.message}")
            } finally {
                asrScheduled.set(false)
                if (latestAudio.get() != null && !paused) scheduleAsr()
            }
        }
    }

    private fun previewOriginal(text: String) {
        val preview = subtitleBuffer.preview(text)
        if (preview.isBlank()) return
        uiExecutor.execute { originalText.text = preview }
    }

    private fun bufferStableSubtitle(text: String, sourceLanguage: SourceLanguage) {
        val item = subtitleBuffer.append(text, sourceLanguage)
        uiExecutor.execute { originalText.text = item.displayText }
        pendingSubtitleCommit?.let(mainHandler::removeCallbacks)
        val commit = Runnable { commitBufferedSubtitle() }
        pendingSubtitleCommit = commit
        val delay = if (item.shouldCommitNow) 0L else SUBTITLE_COMMIT_DELAY_MS
        mainHandler.postDelayed(commit, delay)
    }

    private fun commitBufferedSubtitle() {
        val item = subtitleBuffer.consume() ?: return
        pendingSubtitleCommit = null
        updateOriginal(item.contextText)
        if (item.language == SourceLanguage.CHINESE) {
            latestTranslation.set(null)
            translatedText.text = item.displayText
            updateStatus("中文识别中")
            return
        }
        latestTranslation.set(
            TranslationRequest(
                text = item.displayText.translationSnippet(),
                stableAtMs = SystemClock.elapsedRealtime(),
                language = item.language,
                generation = sessionGeneration.get()
            )
        )
        translatedText.text = "翻译中…"
        updateStatus("${item.language.displayName}识别中")
        scheduleTranslation()
    }

    private fun scheduleTranslation() {
        if (!translationScheduled.compareAndSet(false, true)) return
        translationExecutor.execute {
            try {
                while (!paused) {
                    val request = latestTranslation.getAndSet(null) ?: break
                    if (request.generation != sessionGeneration.get()) continue
                    val result = translator?.translate(request.text, request.language) ?: break
                    if (request.generation == sessionGeneration.get()) {
                        uiExecutor.execute {
                            if (request.generation == sessionGeneration.get()) {
                                translatedText.text = result.translated.cleanTranslatedText(request.text)
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                updateStatus("翻译失败：${error.message}")
            } finally {
                translationScheduled.set(false)
                if (latestTranslation.get() != null && !paused) scheduleTranslation()
            }
        }
    }

    private fun showWindows() {
        originalText = textView("等待语音…", 14f, 0xFFD7D7D7.toInt())
        translatedText = textView("", 20f, Color.WHITE).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val subtitle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(9), dp(18), dp(10))
            background = rounded(0xCC111318.toInt(), dp(12).toFloat())
            addView(originalText)
            addView(translatedText)
        }
        subtitleView = subtitle
        val subtitleParams = WindowManager.LayoutParams(
            resources.displayMetrics.widthPixels - dp(32),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(52)
        }
        subtitle.setOnTouchListener(DragTouchListener(subtitle, subtitleParams))
        windows.addView(subtitle, subtitleParams)

        statusText = textView("准备中", 12f, Color.WHITE)
        languageButton = capsuleButton(language.shortLabel()) { switchLanguage() }
        pauseButton = capsuleButton("暂停") { togglePause() }
        micButton = capsuleButton("麦克风") { confirmMicrophone() }
        val close = capsuleButton("×") { stopSelf() }
        val controller = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(7), dp(5))
            background = rounded(0xE62B2E35.toInt(), dp(999).toFloat())
            addView(statusText)
            addView(languageButton)
            addView(pauseButton)
            addView(micButton)
            addView(close)
        }
        controllerView = controller
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(12)
            y = dp(10)
        }
        statusText.setOnTouchListener(DragTouchListener(controller, params))
        windows.addView(controller, params)
    }

    private fun switchLanguage() {
        val next = when (language) {
            SourceLanguage.AUTO -> SourceLanguage.JAPANESE
            SourceLanguage.JAPANESE -> SourceLanguage.ENGLISH
            SourceLanguage.ENGLISH -> SourceLanguage.CHINESE
            SourceLanguage.CHINESE -> SourceLanguage.AUTO
        }
        capture?.stop()
        capture = null
        initializeSession(next)
    }

    private fun togglePause() {
        paused = !paused
        if (paused) {
            pendingSubtitleCommit?.let(mainHandler::removeCallbacks)
            pendingSubtitleCommit = null
            commitBufferedSubtitle()
        } else {
            scheduleTranslation()
        }
        pauseButton.text = if (paused) "继续" else "暂停"
        updateStatus(if (paused) "已暂停" else "识别中")
    }

    private fun confirmMicrophone() {
        val now = SystemClock.elapsedRealtime()
        if (now > micConfirmationUntil) {
            micConfirmationUntil = now + 5_000
            micButton.text = "再次确认"
            Toast.makeText(this, "再次点击后将使用麦克风收音", Toast.LENGTH_SHORT).show()
            return
        }
        micButton.text = "麦克风"
        startMicCapture()
    }

    private fun updateOriginal(text: String) = uiExecutor.execute { originalText.text = text }
    private fun updateStatus(text: String) = uiExecutor.execute { if (::statusText.isInitialized) statusText.text = "● $text" }

    override fun onDestroy() {
        sessionGeneration.incrementAndGet()
        paused = true
        pendingSubtitleCommit?.let(mainHandler::removeCallbacks)
        pendingSubtitleCommit = null
        capture?.stop()
        capture = null
        projection?.unregisterCallback(projectionCallback)
        projection?.stop()
        projection = null
        subtitleView?.let { runCatching { windows.removeView(it) } }
        controllerView?.let { runCatching { windows.removeView(it) } }
        asrExecutor.execute {
            recognizer?.close()
            recognizer = null
        }
        translationExecutor.execute {
            translator?.close()
            translator = null
        }
        asrExecutor.shutdown()
        translationExecutor.shutdown()
        super.onDestroy()
    }

    private fun closeEngines() {
        recognizer?.close()
        recognizer = null
        translationExecutor.submit {
            translator?.close()
            translator = null
        }.get()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private inner class DragTouchListener(
        private val windowView: View,
        private val params: WindowManager.LayoutParams
    ) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY; startX = params.x; startY = params.y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (startX - (event.rawX - downX)).toInt()
                    params.y = (startY - (event.rawY - downY)).toInt()
                    windows.updateViewLayout(windowView, params)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
            }
            return false
        }
    }

    private fun textView(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(2), dp(6), dp(2))
    }

    private fun capsuleButton(value: String, click: () -> Unit) = Button(this).apply {
        text = value
        textSize = 11f
        isAllCaps = false
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setTextColor(Color.WHITE)
        background = rounded(0x33FFFFFF, dp(999).toFloat())
        setPadding(dp(9), 0, dp(9), 0)
        setOnClickListener { click() }
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "离线实时字幕", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun notification(content: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.lzz.movsub.R.drawable.lzz_move_t)
            .setContentTitle("MovSub 离线字幕")
            .setContentText(content)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "offline_subtitle_session"
        private const val NOTIFICATION_ID = 4101
        private const val ACTION_START = "com.lzz.movsub.START"
        private const val ACTION_STOP = "com.lzz.movsub.STOP"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_DATA = "projection_data"
        private const val EXTRA_LANGUAGE = "language"
        private const val EXTRA_RUNTIME = "runtime"

        fun start(
            context: Context,
            resultCode: Int,
            data: Intent,
            language: SourceLanguage = SourceLanguage.AUTO,
            runtimePreference: ModelRuntimePreference = ModelRuntimePreference.AUTO
        ) {
            ContextCompat.startForegroundService(context, Intent(context, FloatingSubtitleService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
                putExtra(EXTRA_LANGUAGE, language.code)
                putExtra(EXTRA_RUNTIME, runtimePreference.name)
            })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FloatingSubtitleService::class.java).setAction(ACTION_STOP))
        }
    }
}

private fun Intent?.parcelableIntent(key: String): Intent? {
    if (this == null) return null
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(key, Intent::class.java)
    } else {
        @Suppress("DEPRECATION") getParcelableExtra(key)
    }
}

private const val MAX_TRANSLATION_CHARS = 80
private const val MAX_SUBTITLE_CONTEXT_CHARS = 120
private const val SUBTITLE_COMMIT_DELAY_MS = 900L

private data class BufferedSubtitle(
    val displayText: String,
    val contextText: String,
    val language: SourceLanguage,
    val shouldCommitNow: Boolean
)

private class SubtitleDisplayBuffer {
    private var pendingText = ""
    private var pendingLanguage = SourceLanguage.AUTO
    private val committed = ArrayDeque<String>()

    @Synchronized fun reset() {
        pendingText = ""
        pendingLanguage = SourceLanguage.AUTO
        committed.clear()
    }

    @Synchronized fun preview(text: String): String {
        val normalized = text.normalizedSubtitleText()
        if (normalized.isBlank()) return contextText()
        return normalized.takeLast(MAX_SUBTITLE_CONTEXT_CHARS)
    }

    @Synchronized fun append(text: String, language: SourceLanguage): BufferedSubtitle {
        val normalized = text.normalizedSubtitleText()
        if (normalized.isBlank()) return BufferedSubtitle(pendingText, contextText(), language, false)
        if (pendingLanguage != SourceLanguage.AUTO && pendingLanguage != language) pendingText = ""
        pendingLanguage = language
        pendingText = mergePending(pendingText, normalized)
        return BufferedSubtitle(
            displayText = pendingText,
            contextText = contextText(pendingText),
            language = language,
            shouldCommitNow = pendingText.hasSentenceEnding()
        )
    }

    @Synchronized fun consume(): BufferedSubtitle? {
        val text = pendingText.trim()
        if (text.isBlank()) return null
        val language = pendingLanguage
        pushCommitted(text)
        pendingText = ""
        pendingLanguage = SourceLanguage.AUTO
        return BufferedSubtitle(text, contextText(), language, true)
    }

    private fun mergePending(current: String, next: String): String {
        if (current.isBlank()) return next
        if (next == current || next.endsWith(current) || current.endsWith(next)) return next
        return next
    }

    private fun pushCommitted(text: String) {
        committed.addLast(text)
        while (committed.size > 2) committed.removeFirst()
    }

    private fun contextText(pending: String = ""): String =
        (committed + listOf(pending).filter(String::isNotBlank))
            .joinToString(" ")
            .takeLast(MAX_SUBTITLE_CONTEXT_CHARS)
}

private fun String.normalizedSubtitleText(): String = trim().replace(Regex("\\s+"), " ")

private fun String.hasSentenceEnding(): Boolean = lastOrNull() in setOf('。', '！', '？', '.', '!', '?')

private val SourceLanguage.displayName: String
    get() = when (this) {
        SourceLanguage.AUTO -> "日英自动"
        SourceLanguage.JAPANESE -> "日语"
        SourceLanguage.ENGLISH -> "英语"
        SourceLanguage.CHINESE -> "中文"
    }

private fun SourceLanguage.shortLabel(): String = when (this) {
    SourceLanguage.AUTO -> "日/英自动"
    SourceLanguage.JAPANESE -> "日 → 中"
    SourceLanguage.ENGLISH -> "英 → 中"
    SourceLanguage.CHINESE -> "中文"
}

private fun SourceLanguage.resolveForTranslation(text: String): SourceLanguage {
    if (this != SourceLanguage.AUTO) return this
    return when {
        text.any { it in '\u4e00'..'\u9fff' } -> SourceLanguage.CHINESE
        text.any { it in '\u3040'..'\u30ff' || it in '\u31f0'..'\u31ff' } -> SourceLanguage.JAPANESE
        text.any { it in 'A'..'Z' || it in 'a'..'z' } -> SourceLanguage.ENGLISH
        else -> SourceLanguage.JAPANESE
    }
}

private fun String.translationSnippet(): String {
    val normalized = trim().replace(Regex("\\s+"), " ")
    if (normalized.length <= MAX_TRANSLATION_CHARS) return normalized
    val tail = normalized.takeLast(MAX_TRANSLATION_CHARS)
    val sentenceStart = tail.indexOfAny(charArrayOf('。', '！', '？', '.', '!', '?'))
    return if (sentenceStart >= 0 && sentenceStart + 1 < tail.length) {
        tail.substring(sentenceStart + 1).trim()
    } else {
        tail.trim()
    }
}

private fun String.cleanTranslatedText(source: String): String {
    val value = trim()
    if (value.isEmpty()) return "翻译失败"
    if (value == source.trim()) return "翻译失败"
    return value
}

private fun ModelRuntimePreference.label(): String = when (this) {
    ModelRuntimePreference.AUTO -> "自动运行时"
    ModelRuntimePreference.QUALCOMM_QNN -> "高通 QNN"
    ModelRuntimePreference.CPU -> "MTK/通用 CPU"
}

private data class TranslationRequest(
    val text: String,
    val stableAtMs: Long,
    val language: SourceLanguage,
    val generation: Long
)
