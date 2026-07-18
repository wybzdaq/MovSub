package com.lzz.movsub.speech

import com.lzz.movsub.model.AsrModelManifest
import com.lzz.movsub.model.InstalledModelPack
import com.lzz.movsub.model.ModelFileDigest
import com.lzz.movsub.model.ModelPackManifest
import com.lzz.movsub.model.TranslationModelManifest
import com.lzz.movsub.session.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QnnSenseVoicePathsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun resolvesGenericQnnModelAndWritableContextCache() {
        val root = temporaryFolder.newFolder("auto-pack")
        val cacheRoot = temporaryFolder.newFolder("qnn-cache")
        val pack = InstalledModelPack(root, manifest())

        val paths = QnnSenseVoicePaths.from(pack, cacheRoot)

        assertEquals(root.resolve("asr/libmodel.so").canonicalFile, paths.model)
        assertEquals(root.resolve("asr/tokens.txt").canonicalFile, paths.tokens)
        assertEquals(cacheRoot.resolve("${root.name}/sense-voice.bin").canonicalFile, paths.contextBinary)
        assertTrue(cacheRoot.resolve(root.name).isDirectory)
    }

    @Test
    fun resolvesPrecompiledSm8850ContextWithoutACompilerModel() {
        val root = temporaryFolder.newFolder("sm8850-pack")
        val cacheRoot = temporaryFolder.newFolder("qnn-cache-sm8850")
        val manifest = manifest().copy(
            asr = AsrModelManifest(
                engine = ModelPackManifest.ASR_ENGINE_SENSE_VOICE,
                contextBinary = "asr/model.bin",
                tokens = "asr/tokens.txt",
                maxWindowMs = 5_000
            )
        )
        val pack = InstalledModelPack(root, manifest)

        val paths = QnnSenseVoicePaths.from(pack, cacheRoot)

        assertEquals(null, paths.model)
        assertEquals(root.resolve("asr/model.bin").canonicalFile, paths.contextBinary)
        assertTrue(!cacheRoot.resolve(root.name).exists())
    }

    @Test
    fun mapsRequestedLanguageToSenseVoiceConfiguration() {
        assertEquals("", SourceLanguage.AUTO.senseVoiceCode())
        assertEquals("ja", SourceLanguage.JAPANESE.senseVoiceCode())
        assertEquals("en", SourceLanguage.ENGLISH.senseVoiceCode())
    }

    @Test
    fun acceptsTheIqoo15Sm8850SocName() {
        QnnDeviceCompatibility.requireSupportedSoc("Qualcomm Technologies, Inc SM8850")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsADeviceThatCannotLoadTheBundledV81Runtime() {
        QnnDeviceCompatibility.requireSupportedSoc("SM8550")
    }

    @Test
    fun retriesGenericModelOnceAfterRemovingAStaleGeneratedContext() {
        val cache = temporaryFolder.newFolder("stale-context")
        cache.resolve("sense-voice.bin").writeText("partial")
        var attempts = 0

        val result = GeneratedQnnCacheRecovery.run(cache, generated = true) {
            attempts += 1
            if (attempts == 1) error("invalid context")
            assertFalse(cache.resolve("sense-voice.bin").exists())
            "ready"
        }

        assertEquals("ready", result)
        assertEquals(2, attempts)
    }

    @Test(expected = IllegalStateException::class)
    fun neverDeletesOrRetriesAPrecompiledContext() {
        val packDirectory = temporaryFolder.newFolder("precompiled")
        val context = packDirectory.resolve("model.bin").apply { writeText("official") }

        try {
            GeneratedQnnCacheRecovery.run(packDirectory, generated = false) {
                error("incompatible runtime")
            }
        } finally {
            assertTrue(context.isFile)
        }
    }

    private fun manifest(): ModelPackManifest = ModelPackManifest(
        schemaVersion = 1,
        packId = "auto.test.pack",
        language = SourceLanguage.AUTO,
        version = "1",
        asr = AsrModelManifest(
            engine = ModelPackManifest.ASR_ENGINE_SENSE_VOICE,
            model = "asr/libmodel.so",
            tokens = "asr/tokens.txt",
            maxWindowMs = 5_000
        ),
        translation = TranslationModelManifest(
            engine = ModelPackManifest.TRANSLATION_ENGINE,
            encoder = "translation/encoder.onnx",
            decoder = "translation/decoder.onnx",
            cacheInitializer = "translation/cache.onnx",
            embedAndLmHead = "translation/embed.onnx",
            tokenizer = "translation/tokenizer.model"
        ),
        files = listOf(
            "asr/libmodel.so",
            "asr/tokens.txt",
            "translation/encoder.onnx",
            "translation/decoder.onnx",
            "translation/cache.onnx",
            "translation/embed.onnx",
            "translation/tokenizer.model"
        ).associateWith { ModelFileDigest("0".repeat(64), 1) }
    )
}
