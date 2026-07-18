package com.lzz.movsub.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class ModelImportProgressTest {
    @Test
    fun calculatesBoundedPercentForKnownLength() {
        assertEquals(0, ModelImportProgress(0, 100).percent)
        assertEquals(37, ModelImportProgress(37, 100).percent)
        assertEquals(100, ModelImportProgress(120, 100).percent)
    }

    @Test
    fun unknownLengthHasNoFakePercent() {
        assertNull(ModelImportProgress(50, -1).percent)
    }

    @Test
    fun streamReportsStartDistinctPercentagesAndCompletion() {
        val events = mutableListOf<ModelImportProgress>()
        val source = ByteArray(100) { it.toByte() }
        val stream = ModelImportProgressInputStream(
            ByteArrayInputStream(source),
            totalBytes = source.size.toLong(),
            onProgress = events::add
        )

        while (stream.read() >= 0) Unit

        assertEquals(0, events.first().percent)
        assertEquals(100, events.last().percent)
        assertTrue(events.last().complete)
        assertEquals(events.mapNotNull { it.percent }.distinct(), events.mapNotNull { it.percent })
    }

    @Test
    fun bufferedReadsNeverReportMoreThanOneEventPerPercentagePoint() {
        val events = mutableListOf<ModelImportProgress>()
        val source = ByteArray(10_000)
        val stream = ModelImportProgressInputStream(
            ByteArrayInputStream(source),
            totalBytes = source.size.toLong(),
            onProgress = events::add
        )
        val buffer = ByteArray(17)

        while (stream.read(buffer) >= 0) Unit

        assertTrue(events.size <= 102)
        assertEquals(100, events.last().percent)
        assertTrue(events.last().complete)
    }
}
