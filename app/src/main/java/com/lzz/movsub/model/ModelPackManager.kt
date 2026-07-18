package com.lzz.movsub.model

import android.content.Context
import android.net.Uri
import com.lzz.movsub.session.SourceLanguage

class ModelPackManager(context: Context) {
    private val appContext = context.applicationContext
    private val installer = ModelPackInstaller(appContext.filesDir.resolve("model-packs"))

    fun import(uri: Uri): ModelInstallResult {
        val input = requireNotNull(appContext.contentResolver.openInputStream(uri)) {
            "无法打开模型包"
        }
        return input.use(installer::install)
    }

    fun activePack(language: SourceLanguage): InstalledModelPack? {
        installer.activePack(language)?.let { return it }
        if (language == SourceLanguage.AUTO) return null
        return installer.activePack(SourceLanguage.AUTO)
            ?.takeIf { it.manifest.asr.engine == ModelPackManifest.ASR_ENGINE_SENSE_VOICE }
    }
}
