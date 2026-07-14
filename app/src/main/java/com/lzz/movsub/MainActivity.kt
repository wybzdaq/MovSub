package com.lzz.movsub

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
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

    private val modelPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                modelManager.importModel(uri)
            }.onSuccess {
                updateStatus()
            }.onFailure {
                modelStatusView.text = "模型导入失败：${it.message ?: "unknown"}"
            }
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            FloatingSubtitleService.start(
                context = this,
                resultCode = result.resultCode,
                data = result.data!!
            )
            statusView.text = "已启动悬浮字幕面板"
        } else {
            statusView.text = "未获得系统音频采集授权"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(createContentView())
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun createContentView(): LinearLayout {
        statusView = TextView(this).apply {
            textSize = 16f
            text = "准备启动 MovSub Helper"
        }

        modelStatusView = TextView(this).apply {
            textSize = 14f
            text = "模型状态检查中"
        }

        val modelHintView = TextView(this).apply {
            textSize = 13f
            text = "已内置 whisper.cpp 多语言模型：ggml-tiny.bin / ggml-base.bin。首次启动会自动安装 ggml-tiny.bin；如需替换模型，可点击导入 whisper 模型。"
        }

        val importModelButton = Button(this).apply {
            text = "导入 whisper 模型"
            setOnClickListener { pickModelFile() }
        }

        val overlayButton = Button(this).apply {
            text = "开启悬浮窗权限"
            setOnClickListener { openOverlaySettings() }
        }

        val notificationButton = Button(this).apply {
            text = "申请通知和麦克风权限"
            setOnClickListener { requestRuntimePermissions() }
        }

        val startButton = Button(this).apply {
            text = "启动字幕悬浮窗"
            setOnClickListener { startSubtitleOverlay() }
        }

        val stopButton = Button(this).apply {
            text = "关闭字幕悬浮窗"
            setOnClickListener {
                FloatingSubtitleService.stop(this@MainActivity)
                statusView.text = "已关闭悬浮字幕面板"
            }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 48)
            addView(statusView)
            addView(modelStatusView)
            addView(modelHintView)
            addView(importModelButton)
            addView(overlayButton)
            addView(notificationButton)
            addView(startButton)
            addView(stopButton)
        }
    }

    private fun updateStatus() {
        statusView.text = if (Settings.canDrawOverlays(this)) {
            "悬浮窗权限已开启，可启动字幕面板"
        } else {
            "请先开启悬浮窗权限"
        }

        modelStatusView.text = when (val status = modelManager.getModelStatus()) {
            is ModelStatus.Ready -> "模型已就绪：${status.path}\n大小：${status.sizeBytes / 1024 / 1024} MB"
            is ModelStatus.Missing -> "模型未导入，目标路径：${status.expectedPath}"
        }
    }

    private fun pickModelFile() {
        modelPickerLauncher.launch(arrayOf("application/octet-stream", "*/*"))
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

        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }
}
