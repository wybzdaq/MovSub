package com.lzz.movsub

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.lzz.movsub.BuildConfig
import com.lzz.movsub.model.ModelImportProgress
import com.lzz.movsub.model.ModelInstallResult
import com.lzz.movsub.model.ModelPackManager
import com.lzz.movsub.overlay.FloatingSubtitleService
import com.lzz.movsub.session.ModelRuntimePreference
import com.lzz.movsub.session.SourceLanguage
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val modelPacks by lazy { ModelPackManager(this) }
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var selectedLanguage = SourceLanguage.AUTO
    private var selectedRuntime = ModelRuntimePreference.AUTO
    private lateinit var permissionStatus: TextView
    private lateinit var modelStatus: TextView
    private lateinit var modelImportProgress: ProgressBar
    private lateinit var modelImportButton: Button
    private lateinit var startButton: Button
    private var modelImporting = false
    private var modelImportResult: String? = null
    private var modelImportSucceeded = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            FloatingSubtitleService.start(this, result.resultCode, result.data!!, selectedLanguage, selectedRuntime)
            permissionStatus.text = "字幕服务已启动，可以返回播放器"
        } else {
            permissionStatus.text = "系统内音采集授权未完成"
        }
    }

    private val modelPackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importModelPack(uri)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { updateStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(contentView())
        ensureBuiltInModelInstalled()
        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun ensureBuiltInModelInstalled() {
        if (modelPacks.activePack(SourceLanguage.AUTO, selectedRuntime) != null) return
        modelImporting = true
        modelImportResult = null
        modelImportSucceeded = false
        modelImportProgress.progress = 0
        modelImportProgress.isIndeterminate = false
        modelImportProgress.visibility = View.VISIBLE
        modelStatus.setTextColor(0xFF575B66.toInt())
        modelStatus.text = "正在安装内置模型…"
        updateStatus()
        ioExecutor.execute {
            val result = runCatching {
                modelPacks.installBuiltIn(BuildConfig.BUILT_IN_MODEL_ASSET) { progress ->
                    runOnUiThread { showModelImportProgress(progress) }
                }
            }.getOrElse { error ->
                ModelInstallResult.Failure(error.message ?: "内置模型安装失败", null)
            }
            runOnUiThread {
                modelImporting = false
                modelImportProgress.visibility = View.GONE
                when (result) {
                    is ModelInstallResult.Success -> {
                        modelImportSucceeded = true
                        modelImportResult = "内置模型已安装 ✓ · ${result.pack.manifest.version}"
                    }
                    is ModelInstallResult.Failure -> {
                        modelImportSucceeded = false
                        modelImportResult = "内置模型安装失败：${result.message}"
                    }
                }
                updateStatus()
            }
        }
    }

    private fun contentView(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(36), dp(22), dp(28))
            setBackgroundColor(0xFFF7F7FA.toInt())
        }
        root.addView(label("MovSub", 30f, 0xFF17191E.toInt()).apply { gravity = Gravity.CENTER })
        root.addView(label("日语 / 英语视频 · 离线中文字幕", 14f, 0xFF6D7078.toInt()).apply {
            gravity = Gravity.CENTER
        })
        root.addView(label("v${appVersionName()} · SM8850 / HTP V81", 12f, 0xFF8A8D95.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(20))
        })

        modelStatus = label("检查模型包…", 14f, 0xFF575B66.toInt())
        modelImportProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            isIndeterminate = false
        }
        val languageGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            val automatic = radio("日英自动", true)
            val chinese = radio("中文识别", false)
            val japanese = radio("日 → 中", false)
            val english = radio("英 → 中", false)
            addView(automatic, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)))
            addView(chinese, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)))
            addView(japanese, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)))
            addView(english, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)))
            setOnCheckedChangeListener { _, checked ->
                selectedLanguage = when (checked) {
                    chinese.id -> SourceLanguage.CHINESE
                    japanese.id -> SourceLanguage.JAPANESE
                    english.id -> SourceLanguage.ENGLISH
                    else -> SourceLanguage.AUTO
                }
                updateStatus()
            }
        }
        val runtimeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            val auto = radio("自动", true)
            val qnn = radio("高通 QNN", false)
            val cpu = radio("MTK CPU", false)
            addView(auto, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(qnn, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(cpu, LinearLayout.LayoutParams(0, dp(52), 1f))
            setOnCheckedChangeListener { _, checked ->
                selectedRuntime = when (checked) {
                    qnn.id -> ModelRuntimePreference.QUALCOMM_QNN
                    cpu.id -> ModelRuntimePreference.CPU
                    else -> ModelRuntimePreference.AUTO
                }
                updateStatus()
            }
        }
        modelImportButton = button("导入离线模型包 (.zip)", false) {
            if (!modelImporting) {
                modelPackLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
            }
        }
        root.addView(card(
            "1. 离线模型与语言",
            languageGroup,
            label("运行时", 13f, 0xFF6D7078.toInt()),
            runtimeGroup,
            modelStatus,
            modelImportProgress,
            modelImportButton
        ))

        permissionStatus = label("检查权限…", 14f, 0xFF575B66.toInt())
        root.addView(card("2. 必需权限", permissionStatus,
            button("开启悬浮窗权限", false) { openOverlaySettings() },
            button("授予通知 / 麦克风权限", false) { requestPermissions() }))

        startButton = button("启动实时字幕", true) { startSubtitles() }
        root.addView(card("3. 开始", label("字幕条不拦截播放器触摸；底部胶囊可单独拖动。", 13f, 0xFF6D7078.toInt()),
            startButton,
            button("停止字幕", false) { FloatingSubtitleService.stop(this) }))

        return ScrollView(this).apply { addView(root) }
    }

    private fun importModelPack(uri: Uri) {
        modelImporting = true
        modelImportResult = null
        modelImportSucceeded = false
        modelImportProgress.progress = 0
        modelImportProgress.isIndeterminate = false
        modelImportProgress.visibility = View.VISIBLE
        modelStatus.setTextColor(0xFF575B66.toInt())
        modelStatus.text = "正在读取模型包 · 0%"
        updateStatus()
        ioExecutor.execute {
            val result = runCatching {
                modelPacks.import(uri) { progress ->
                    runOnUiThread { showModelImportProgress(progress) }
                }
            }
                .getOrElse { ModelInstallResult.Failure(it.message ?: "导入失败", null) }
            runOnUiThread {
                modelImporting = false
                modelImportProgress.visibility = View.GONE
                when (result) {
                    is ModelInstallResult.Success -> {
                        modelImportSucceeded = true
                        modelImportResult = "模型导入成功 ✓ · ${result.pack.manifest.language.label()} ${result.pack.manifest.version}"
                        Toast.makeText(this, "模型导入并校验成功", Toast.LENGTH_LONG).show()
                    }
                    is ModelInstallResult.Failure -> {
                        modelImportSucceeded = false
                        modelImportResult = "模型导入失败：${result.message}"
                        Toast.makeText(this, "模型导入失败", Toast.LENGTH_LONG).show()
                    }
                }
                updateStatus()
            }
        }
    }

    private fun showModelImportProgress(progress: ModelImportProgress) {
        if (!modelImporting) return
        val percent = progress.percent
        if (progress.complete) {
            modelImportProgress.isIndeterminate = true
            modelStatus.text = "文件读取完成，正在校验 SHA-256 并激活…"
        } else if (percent != null) {
            modelImportProgress.isIndeterminate = false
            modelImportProgress.progress = percent
            modelStatus.text = "正在读取模型包 · $percent%"
        } else {
            modelImportProgress.isIndeterminate = true
            modelStatus.text = "正在读取模型包 · ${progress.bytesRead / (1024 * 1024)} MB"
        }
    }

    private fun updateStatus() {
        val pack = modelPacks.activePack(selectedLanguage, selectedRuntime)
        if (!modelImporting) {
            modelStatus.text = modelImportResult ?: pack?.let {
                "${selectedLanguage.label()} · ${selectedRuntime.label()} 模型已就绪 ✓ · ${it.manifest.version}"
            } ?: "尚未安装${selectedLanguage.label()} · ${selectedRuntime.label()} 完整模型包"
            modelStatus.setTextColor(
                when {
                    modelImportSucceeded -> 0xFF168548.toInt()
                    modelImportResult != null -> 0xFFC62828.toInt()
                    pack != null -> 0xFF168548.toInt()
                    else -> 0xFF575B66.toInt()
                }
            )
        }

        val overlay = Settings.canDrawOverlays(this)
        val audio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        permissionStatus.text = buildString {
            append(if (overlay) "悬浮窗已授权" else "需要悬浮窗权限")
            append(" · ")
            append(if (audio) "麦克风回退可用" else "麦克风回退未授权")
        }
        modelImportButton.isEnabled = !modelImporting
        modelImportButton.alpha = if (modelImporting) 0.45f else 1f
        startButton.isEnabled = !modelImporting && overlay && audio && pack != null
        startButton.alpha = if (startButton.isEnabled) 1f else 0.45f
    }

    private fun startSubtitles() {
        if (modelImporting) {
            modelStatus.text = "模型仍在导入，请等待成功提示"
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionStatus.text = "请先授予录音权限，系统内音采集也需要此权限"
            requestPermissions()
            return
        }
        if (modelPacks.activePack(selectedLanguage, selectedRuntime) == null) {
            modelStatus.text = "请先导入${selectedLanguage.label()} · ${selectedRuntime.label()} 模型包"
            return
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun openOverlaySettings() = startActivity(Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:$packageName")
    ))

    private fun requestPermissions() {
        val requested = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (requested.isNotEmpty()) permissionLauncher.launch(requested.toTypedArray())
    }

    private fun card(title: String, vararg children: android.view.View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(17), dp(15), dp(17), dp(16))
        background = rounded(0xFFFFFFFF.toInt(), dp(18).toFloat(), 0xFFE2E3E8.toInt())
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(13) }
        addView(label(title, 17f, 0xFF202228.toInt()))
        children.forEach(::addView)
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(0, dp(4), 0, dp(4))
    }

    private fun radio(value: String, checked: Boolean) = RadioButton(this).apply {
        id = android.view.View.generateViewId()
        text = value
        isChecked = checked
        textSize = 13f
        setTextColor(0xFF343740.toInt())
        buttonTintList = android.content.res.ColorStateList.valueOf(0xFF5865F2.toInt())
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        setSingleLine(false)
        setPadding(0, 0, 0, 0)
    }

    private fun button(value: String, primary: Boolean, click: () -> Unit) = Button(this).apply {
        text = value; isAllCaps = false; textSize = 14f
        setTextColor(if (primary) Color.WHITE else 0xFF343740.toInt())
        background = rounded(if (primary) 0xFF5865F2.toInt() else 0xFFF0F1F5.toInt(), dp(999).toFloat())
        layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(9) }
        setOnClickListener { click() }
    }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius; if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun SourceLanguage.label() = when (this) {
        SourceLanguage.AUTO -> "日英自动"
        SourceLanguage.JAPANESE -> "日语"
        SourceLanguage.ENGLISH -> "英语"
        SourceLanguage.CHINESE -> "中文"
    }

    private fun ModelRuntimePreference.label() = when (this) {
        ModelRuntimePreference.AUTO -> "自动运行时"
        ModelRuntimePreference.QUALCOMM_QNN -> "高通 QNN"
        ModelRuntimePreference.CPU -> "MTK/通用 CPU"
    }

    private fun appVersionName(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
