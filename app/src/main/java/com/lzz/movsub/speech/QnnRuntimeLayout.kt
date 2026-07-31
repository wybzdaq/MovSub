package com.lzz.movsub.speech

import java.io.File

object QnnRuntimeLayout {
    private val requiredLibraries = listOf(
        "libQnnHtp.so",
        "libQnnHtpPrepare.so",
        "libQnnHtpV81Skel.so",
        "libQnnHtpV81Stub.so",
        "libQnnSystem.so",
        "libsherpa-onnx-jni.so"
    )

    fun requireExtracted(nativeLibraryDir: File): File {
        val directory = nativeLibraryDir.canonicalFile
        check(directory.isDirectory) {
            "QNN 原生库目录不存在：${directory.absolutePath}；请安装开启原生库解包的 APK"
        }
        requiredLibraries.forEach { name ->
            val library = directory.resolve(name)
            check(library.isFile && library.length() > 0L) {
                "QNN 原生库未解包或文件为空：$name"
            }
        }
        return directory
    }
}
