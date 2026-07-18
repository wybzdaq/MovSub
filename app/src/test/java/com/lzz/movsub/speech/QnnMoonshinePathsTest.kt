package com.lzz.movsub.speech

import com.lzz.movsub.model.AsrModelManifest
import com.lzz.movsub.model.InstalledModelPack
import com.lzz.movsub.model.ModelFileDigest
import com.lzz.movsub.model.ModelPackManifest
import com.lzz.movsub.model.TranslationModelManifest
import com.lzz.movsub.session.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QnnMoonshinePathsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `resolves model files and writable qnn cache outside installed pack`() {
        val root = temporaryFolder.newFolder("ja-pack")
        val cacheRoot = temporaryFolder.newFolder("qnn-cache")
        val pack = InstalledModelPack(root, manifest())

        val paths = QnnMoonshinePaths.from(pack, cacheRoot)

        assertEquals(root.resolve("asr/libencoder.so").canonicalFile, paths.encoder)
        assertEquals(root.resolve("asr/libdecoder.so").canonicalFile, paths.decoder)
        assertEquals(root.resolve("asr/tokens.txt").canonicalFile, paths.tokens)
        assertEquals(cacheRoot.resolve("${root.name}/encoder.bin").canonicalFile, paths.encoderContext)
        assertEquals(cacheRoot.resolve("${root.name}/decoder.bin").canonicalFile, paths.decoderContext)
        assertTrue(cacheRoot.resolve(root.name).isDirectory)
    }

    private fun manifest(): ModelPackManifest = ModelPackManifest(
        schemaVersion = 1,
        packId = "ja.test.pack",
        language = SourceLanguage.JAPANESE,
        version = "1",
        asr = AsrModelManifest(
            engine = ModelPackManifest.ASR_ENGINE,
            encoder = "asr/libencoder.so",
            decoder = "asr/libdecoder.so",
            tokens = "asr/tokens.txt",
            maxWindowMs = 5_000
        ),
        translation = TranslationModelManifest(
            engine = ModelPackManifest.TRANSLATION_ENGINE,
            encoder = "translation/encoder.onnx",
            decoder = "translation/decoder.onnx",
            cacheInitializer = "translation/cache.onnx",
            embedAndLmHead = "translation/embed.onnx",
            tokenizer = "translation/tokenizer.json"
        ),
        files = listOf(
            "asr/libencoder.so",
            "asr/libdecoder.so",
            "asr/tokens.txt",
            "translation/encoder.onnx",
            "translation/decoder.onnx",
            "translation/cache.onnx",
            "translation/embed.onnx",
            "translation/tokenizer.json"
        ).associateWith { ModelFileDigest("0".repeat(64), 1) }
    )
}
