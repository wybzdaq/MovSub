package com.lzz.movsub.translate

import com.lzz.movsub.session.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationMemoryTest {
    @Test
    fun `caches by normalized text and language and evicts least recently used`() {
        val memory = TranslationMemory(capacity = 2)
        memory.put(SourceLanguage.JAPANESE, "  hello ", "一")
        memory.put(SourceLanguage.ENGLISH, "hello", "二")

        assertEquals("一", memory.get(SourceLanguage.JAPANESE, "hello"))
        memory.put(SourceLanguage.JAPANESE, "world", "三")

        assertNull(memory.get(SourceLanguage.ENGLISH, "hello"))
        assertEquals("一", memory.get(SourceLanguage.JAPANESE, "hello"))
        assertEquals("三", memory.get(SourceLanguage.JAPANESE, "world"))
    }
}
