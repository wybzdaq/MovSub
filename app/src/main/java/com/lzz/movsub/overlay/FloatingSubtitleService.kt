package com.lzz.movsub.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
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

class FloatingSubtitleService : Service() {
    private lateinit var windowManager: WindowManager
    private var overlayView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastWindowX = 0
    private var lastWindowY = 0
    private var isPaused = false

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
            projectionManager.getMediaProjection(resultCode, data)
            showOverlay()
        } else {
            stopSelf()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        overlayView?.let { windowManager.removeView(it) }
        overlayView = null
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

        val translatedText = TextView(this).apply {
            text = "中文字幕将在这里显示。"
            textSize = 17f
            setTextColor(0xFFFFFFFF.toInt())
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
            addView(closeButton)
        }

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            setBackgroundColor(0xCC111111.toInt())
            alpha = 0.7f
            addView(originalText)
            addView(translatedText)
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
