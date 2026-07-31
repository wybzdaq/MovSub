package com.lzz.movsub.model

import java.io.FilterInputStream
import java.io.InputStream

data class ModelImportProgress(
    val bytesRead: Long,
    val totalBytes: Long,
    val complete: Boolean = false
) {
    val percent: Int?
        get() = if (totalBytes > 0L) {
            ((bytesRead.coerceAtLeast(0L) * 100L) / totalBytes)
                .coerceIn(0L, 100L)
                .toInt()
        } else {
            null
        }
}

class ModelImportProgressInputStream(
    input: InputStream,
    private val totalBytes: Long,
    private val onProgress: (ModelImportProgress) -> Unit
) : FilterInputStream(input) {
    private var bytesRead = 0L
    private var lastPercent = 0
    private var nextUnknownReport = UNKNOWN_LENGTH_STEP_BYTES
    private var completionReported = false

    init {
        onProgress(ModelImportProgress(0L, totalBytes))
    }

    override fun read(): Int {
        val value = super.read()
        record(if (value >= 0) 1 else -1)
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        record(count)
        return count
    }

    private fun record(count: Int) {
        if (count < 0) {
            reportCompletion()
            return
        }
        bytesRead += count
        if (totalBytes > 0L) {
            val progress = ModelImportProgress(bytesRead, totalBytes)
            val currentPercent = requireNotNull(progress.percent)
            if (currentPercent in (lastPercent + 1)..99) {
                lastPercent = currentPercent
                onProgress(progress)
            }
        } else if (bytesRead >= nextUnknownReport) {
            onProgress(ModelImportProgress(bytesRead, totalBytes))
            nextUnknownReport = bytesRead + UNKNOWN_LENGTH_STEP_BYTES
        }
    }

    private fun reportCompletion() {
        if (completionReported) return
        completionReported = true
        onProgress(ModelImportProgress(bytesRead, totalBytes, complete = true))
    }

    companion object {
        private const val UNKNOWN_LENGTH_STEP_BYTES = 4L * 1024L * 1024L
    }
}
