package com.lzz.movsub.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ZipEntryValidatorTest {
    @Test
    fun acceptsAndNormalizesAFileBelowThePackRoot() {
        assertEquals("asr/tokens.txt", ZipEntryValidator.validate("asr\\tokens.txt"))
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsParentTraversal() {
        ZipEntryValidator.validate("asr/../../outside")
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsUnixAbsolutePath() {
        ZipEntryValidator.validate("/data/local/tmp/model.so")
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsWindowsAbsolutePath() {
        ZipEntryValidator.validate("C:\\models\\model.so")
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsEmptyPathSegments() {
        ZipEntryValidator.validate("asr//tokens.txt")
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsManifestPathWithDotSegment() {
        ZipEntryValidator.validate("translation/./model.onnx")
    }
}
