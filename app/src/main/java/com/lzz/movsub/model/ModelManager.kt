package com.lzz.movsub.model

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File

class ModelManager(private val context: Context) {
    val modelsDir: File
        get() = File(context.filesDir, MODELS_DIR_NAME).apply { mkdirs() }

    val defaultModelFile: File
        get() = File(modelsDir, DEFAULT_MODEL_NAME)

    fun getModelStatus(): ModelStatus {
        installBundledModelsIfNeeded()
        val readyModels = getInstalledModelFiles()
        return if (readyModels.isNotEmpty()) {
            val preferred = readyModels.firstOrNull { it.name == DEFAULT_MODEL_NAME } ?: readyModels.first()
            ModelStatus.Ready(preferred.absolutePath, preferred.length())
        } else {
            ModelStatus.Missing(File(modelsDir, DEFAULT_MODEL_NAME).absolutePath)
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
        return installBundledModelsIfNeeded()
    }

    fun installBundledModelsIfNeeded(): Boolean {
        var installedAny = false
        getBundledModelNames().forEach { assetName ->
            val target = File(modelsDir, assetName)
            val expectedSize = getAssetSize(assetName)
            Log.d("MovSubDebug", "asset_model_check name=$assetName expected=$expectedSize targetExists=${target.exists()} targetSize=${target.length()}")
            if (!target.exists() || target.length() <= 0L || target.length() != expectedSize) {
                val copied = copyAssetModel(assetName, target)
                Log.d("MovSubDebug", "asset_model_copy name=$assetName copied=$copied targetSize=${target.length()}")
                installedAny = copied || installedAny
            }
        }
        return installedAny
    }

    fun getInstalledModelFiles(): List<File> {
        return modelsDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("ggml-") && it.name.endsWith(".bin") && it.length() > 0L }
            ?.sortedWith(compareBy<File> { modelPriority(it.name) }.thenBy { it.name })
            .orEmpty()
    }

    fun getBundledModelNames(): List<String> {
        return context.assets.list("")
            ?.filter { it.startsWith("ggml-") && it.endsWith(".bin") }
            ?.sortedWith(compareBy<String> { modelPriority(it) }.thenBy { it })
            .orEmpty()
    }

    private fun modelPriority(name: String): Int {
        return when (name) {
            "ggml-tiny.bin" -> 0
            "ggml-base.bin" -> 1
            else -> 10
        }
    }

    private fun copyAssetModel(assetName: String, targetFile: File): Boolean {
        val assetExists = getBundledModelNames().contains(assetName)
        if (!assetExists) return false

        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        context.assets.open(assetName).use { input ->
            tempFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        if (targetFile.exists()) targetFile.delete()
        tempFile.renameTo(targetFile)
        return targetFile.exists() && targetFile.length() == getAssetSize(assetName)
    }

    private fun getAssetSize(assetName: String): Long {
        return runCatching {
            context.assets.openFd(assetName).use { it.length }
        }.getOrElse {
            context.assets.open(assetName).use { input ->
                var total = 0L
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                }
                total
            }
        }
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
