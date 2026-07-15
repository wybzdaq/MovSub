package com.lzz.movsub

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.lzz.movsub.model.ModelManager
import com.lzz.movsub.model.ModelStatus
import com.lzz.movsub.overlay.FloatingSubtitleService

class MainActivity : AppCompatActivity() {
    private lateinit var statusView: TextView
    private lateinit var modelStatusView: TextView
    private val modelManager by lazy { ModelManager(this) }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            FloatingSubtitleService.start(
                context = this,
                resultCode = result.resultCode,
                data = result.data!!
            )
            statusView.text = "字幕悬浮窗已启动"
        } else {
            statusView.text = "未获得系统音频采集授权"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        modelManager.installBundledDefaultModelIfNeeded()
        setContentView(createContentView())
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun createContentView(): ScrollView {
        statusView = label("准备启动 MovSub Helper", 15f, 0xFF6B5248.toInt())
        modelStatusView = label("模型状态检查中", 13f, 0xFF9C8578.toInt())

        val title = label("MovSub Helper", 28f, 0xFF2D1F1A.toInt()).apply {
            gravity = Gravity.CENTER
        }
        val subtitle = label("影片字幕助手 · 英/日转中文 · 本地 whisper", 14f, 0xFF9C8578.toInt()).apply {
            gravity = Gravity.CENTER
        }

        val modelCard = card().apply {
            addView(label("识别模型", 16f, 0xFF2D1F1A.toInt()))
            addView(modelStatusView)
            addView(label("默认使用内置 ggml-tiny.bin；加载失败会自动尝试 ggml-base.bin。", 12f, 0xFF9C8578.toInt()))
        }

        val permissionCard = card().apply {
            addView(label("权限", 16f, Color.WHITE))
            addView(statusView)
            addView(roundedButton("开启悬浮窗权限", false) { openOverlaySettings() })
            addView(roundedButton("申请通知和麦克风权限", false) { requestRuntimePermissions() })
        }

        val actionCard = card().apply {
            addView(label("字幕悬浮窗", 16f, Color.WHITE))
            addView(roundedButton("启动字幕悬浮窗", true) { startSubtitleOverlay() })
            addView(roundedButton("关闭字幕悬浮窗", false) {
                FloatingSubtitleService.stop(this@MainActivity)
                statusView.text = "字幕悬浮窗已关闭"
            })
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(44), dp(24), dp(24))
            setBackgroundColor(0xFFFFF8F4.toInt())
            addView(title)
            addView(subtitle, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(22) })
            addView(modelCard)
            addView(permissionCard)
            addView(actionCard)
        }

        return ScrollView(this).apply {
            setBackgroundColor(0xFFFFF8F4.toInt())
            addView(content)
        }
    }

    private fun updateStatus() {
        statusView.text = if (Settings.canDrawOverlays(this)) {
            "悬浮窗权限已开启"
        } else {
            "请先开启悬浮窗权限"
        }

        modelStatusView.text = when (val status = modelManager.getModelStatus()) {
            is ModelStatus.Ready -> "已加载内置模型：${status.sizeBytes / 1024 / 1024} MB"
            is ModelStatus.Missing -> "内置模型安装失败：${status.expectedPath}"
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestRuntimePermissions() {
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

        if (permissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permissions, 1001)
        }
    }

    private fun startSubtitleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }

        modelManager.installBundledDefaultModelIfNeeded()
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun card(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = roundedDrawable(0xFFFFFFFF.toInt(), dp(22).toFloat(), 0xFFF0DDD4.toInt(), dp(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
    }

    private fun label(text: String, size: Float, color: Int): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            setPadding(0, dp(3), 0, dp(3))
        }
    }

    private fun roundedButton(text: String, primary: Boolean, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 15f
            isAllCaps = false
            setTextColor(if (primary) Color.WHITE else 0xFF6B5248.toInt())
            background = roundedDrawable(
                if (primary) 0xFFE8734A.toInt() else 0xFFFFF0E8.toInt(),
                dp(999).toFloat(),
                if (primary) null else 0xFFF0DDD4.toInt(),
                dp(1)
            )
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply { topMargin = dp(10) }
        }
    }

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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
