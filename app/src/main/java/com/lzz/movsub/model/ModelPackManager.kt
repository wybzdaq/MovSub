package com.lzz.movsub.model

import android.content.Context
import android.net.Uri
import com.lzz.movsub.session.ModelRuntimePreference
import com.lzz.movsub.session.SourceLanguage

class ModelPackManager(context: Context) {
    private val appContext = context.applicationContext
    private val installer = ModelPackInstaller(appContext.filesDir.resolve("model-packs"))

    fun import(
        uri: Uri,
        onProgress: (ModelImportProgress) -> Unit = {}
    ): ModelInstallResult {
        val descriptor = requireNotNull(appContext.contentResolver.openAssetFileDescriptor(uri, "r")) {
            "无法打开模型包"
        }
        return descriptor.use {
            ModelImportProgressInputStream(
                input = it.createInputStream(),
                totalBytes = it.length,
                onProgress = onProgress
            ).use(installer::install)
        }
    }

    fun installBuiltIn(
        assetPath: String,
        onProgress: (ModelImportProgress) -> Unit = {}
    ): ModelInstallResult {
        val descriptor = appContext.assets.openFd(assetPath)
        return descriptor.use {
            ModelImportProgressInputStream(
                input = it.createInputStream(),
                totalBytes = it.length,
                onProgress = onProgress
            ).use(installer::install)
        }
    }

    fun activePack(
        language: SourceLanguage,
        preference: ModelRuntimePreference = ModelRuntimePreference.AUTO
    ): InstalledModelPack? {
        installedCandidates(language, preference).firstOrNull()?.let { return it }
        if (language == SourceLanguage.AUTO) return null
        return installedCandidates(SourceLanguage.AUTO, preference)
            .firstOrNull { language == SourceLanguage.CHINESE || it.manifest.asr.engine.supportsAutoFallback() }
    }

    private fun installedCandidates(
        language: SourceLanguage,
        preference: ModelRuntimePreference
    ): List<InstalledModelPack> {
        val active = installer.activePack(language)
        return (listOfNotNull(active) + installer.installedPacks(language))
            .distinctBy { it.root.absolutePath }
            .filter { it.matches(preference) }
    }
}

private fun InstalledModelPack.matches(preference: ModelRuntimePreference): Boolean = when (preference) {
    ModelRuntimePreference.AUTO -> true
    ModelRuntimePreference.QUALCOMM_QNN -> manifest.asr.engine in setOf(
        ModelPackManifest.ASR_ENGINE_MOONSHINE,
        ModelPackManifest.ASR_ENGINE_SENSE_VOICE
    )
    ModelRuntimePreference.CPU -> manifest.asr.engine == ModelPackManifest.ASR_ENGINE_FUNASR_NANO
}

private fun String.supportsAutoFallback(): Boolean = this in setOf(
    ModelPackManifest.ASR_ENGINE_SENSE_VOICE,
    ModelPackManifest.ASR_ENGINE_FUNASR_NANO
)
