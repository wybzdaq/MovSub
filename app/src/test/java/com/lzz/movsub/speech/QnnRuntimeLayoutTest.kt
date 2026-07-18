package com.lzz.movsub.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QnnRuntimeLayoutTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun acceptsAnExtractedSm8850Runtime() {
        val nativeLibraries = temporaryFolder.newFolder("arm64")
        REQUIRED_LIBRARIES.forEach { nativeLibraries.resolve(it).writeBytes(byteArrayOf(1)) }

        val result = QnnRuntimeLayout.requireExtracted(nativeLibraries)

        assertEquals(nativeLibraries.canonicalFile, result)
    }

    @Test
    fun missingSkelErrorNamesTheRequiredDspLibrary() {
        val nativeLibraries = temporaryFolder.newFolder("missing-skel")
        REQUIRED_LIBRARIES.filterNot { it == "libQnnHtpV81Skel.so" }
            .forEach { nativeLibraries.resolve(it).writeBytes(byteArrayOf(1)) }

        val error = runCatching { QnnRuntimeLayout.requireExtracted(nativeLibraries) }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertTrue(error?.message.orEmpty().contains("libQnnHtpV81Skel.so"))
    }

    @Test
    fun rejectsAnEmptySkelFile() {
        val nativeLibraries = temporaryFolder.newFolder("empty-skel")
        REQUIRED_LIBRARIES.forEach { nativeLibraries.resolve(it).writeBytes(byteArrayOf(1)) }
        nativeLibraries.resolve("libQnnHtpV81Skel.so").writeBytes(byteArrayOf())

        val error = runCatching { QnnRuntimeLayout.requireExtracted(nativeLibraries) }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertTrue(error?.message.orEmpty().contains("libQnnHtpV81Skel.so"))
    }

    companion object {
        private val REQUIRED_LIBRARIES = listOf(
            "libQnnHtp.so",
            "libQnnHtpPrepare.so",
            "libQnnHtpV81Skel.so",
            "libQnnHtpV81Stub.so",
            "libQnnSystem.so",
            "libsherpa-onnx-jni.so"
        )
    }
}
