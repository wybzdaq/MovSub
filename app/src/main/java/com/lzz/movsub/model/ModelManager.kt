package com.lzz.movsub.model

import android.content.Context
import android.net.Uri
import java.io.File

class ModelManager(private val context: Context) {
    val modelsDir: File
        get() = File(context.filesDir, MODELS_DIR_NAME).apply { mkdirs() }

    val defaultModelFile: File
        get() = File(modelsDir, DEFAULT_MODEL_NAME)

    fun getModelStatus(): ModelStatus {
        installBundledDefaultModelIfNeeded()
        val file = defaultModelFile
        return if (file.exists() && file.length() > 0L) {
            ModelStatus.Ready(file.absolutePath, file.length())
        } else {
            ModelStatus.Missing(file.absolutePath)
        }
    }

    fun importModel(uri: Uri): ModelStatus {
        modelsDir.mkdirs()
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "无法打开模型文件" }
            defaultModelFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        return getModelStatus()
    }

    fun installBundledDefaultModelIfNeeded(): Boolean {
        if (defaultModelFile.exists() && defaultModelFile.length() > 0L) return false
        return copyAssetModel(DEFAULT_MODEL_NAME, defaultModelFile)
    }

    fun getBundledModelNames(): List<String> {
        return context.assets.list("")
            ?.filter { it.startsWith("ggml-") && it.endsWith(".bin") }
            ?.sorted()
            .orEmpty()
    }

    private fun copyAssetModel(assetName: String, targetFile: File): Boolean {
        val assetExists = getBundledModelNames().contains(assetName)
        if (!assetExists) return false

        targetFile.parentFile?.mkdirs()
        context.assets.open(assetName).use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        return targetFile.exists() && targetFile.length() > 0L
    }

    companion object {
        private const val MODELS_DIR_NAME = "models"
        const val DEFAULT_MODEL_NAME = "ggml-tiny.bin"
    }
}

sealed interface ModelStatus {
    data class Ready(val path: String, val sizeBytes: Long) : ModelStatus
    data class Missing(val expectedPath: String) : ModelStatus
}
