package com.lzz.movsub.model

import com.lzz.movsub.session.SourceLanguage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModelPackInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun installsAndActivatesAHashVerifiedPack() {
        val root = temporaryFolder.newFolder("packs")
        val installer = ModelPackInstaller(root)

        val result = installer.install(ByteArrayInputStream(packZip("movsub-ja-v1", "1.0.0")))

        assertTrue(result is ModelInstallResult.Success)
        val active = installer.activePack(SourceLanguage.JAPANESE)
        assertNotNull(active)
        assertEquals("movsub-ja-v1", active?.manifest?.packId)
        assertArrayEquals(MODEL_FILES.getValue("asr/tokens.txt"), active?.file("asr/tokens.txt")?.readBytes())
    }

    @Test
    fun failedUpgradeLeavesPreviousPackActive() {
        val root = temporaryFolder.newFolder("packs")
        val installer = ModelPackInstaller(root)
        installer.install(ByteArrayInputStream(packZip("movsub-ja-v1", "1.0.0")))

        val failed = installer.install(
            ByteArrayInputStream(packZip("movsub-ja-v2", "2.0.0", corruptDigest = true))
        )

        assertTrue(failed is ModelInstallResult.Failure)
        assertEquals("movsub-ja-v1", installer.activePack(SourceLanguage.JAPANESE)?.manifest?.packId)
    }

    @Test
    fun traversalEntryCannotWriteOutsideModelRoot() {
        val root = temporaryFolder.newFolder("packs")
        val outside = requireNotNull(root.parentFile).resolve("escaped.txt")
        val installer = ModelPackInstaller(root)
        val bytes = zipOf(mapOf("../escaped.txt" to byteArrayOf(1, 2, 3)))

        val result = installer.install(ByteArrayInputStream(bytes))

        assertTrue(result is ModelInstallResult.Failure)
        assertFalse(outside.exists())
    }

    @Test
    fun reopeningAnInstalledPackUsesTrustedSizesInsteadOfRehashingGigabyteModels() {
        val root = temporaryFolder.newFolder("packs")
        val installer = ModelPackInstaller(root)
        val installed = installer.install(ByteArrayInputStream(packZip("movsub-ja-v1", "1.0.0")))
            as ModelInstallResult.Success
        val tokens = installed.pack.file("asr/tokens.txt")
        tokens.writeBytes("sekont".toByteArray()) // same length; install-time digest remains authoritative

        val reopened = ModelPackInstaller(root).activePack(SourceLanguage.JAPANESE)

        assertNotNull(reopened)
    }

    private fun packZip(packId: String, version: String, corruptDigest: Boolean = false): ByteArray {
        val digests = MODEL_FILES.mapValues { (_, bytes) -> sha256(bytes) }.toMutableMap()
        if (corruptDigest) digests["asr/tokens.txt"] = "0".repeat(64)
        val manifest = """
            {
              "schemaVersion": 1,
              "packId": "$packId",
              "language": "ja",
              "version": "$version",
              "asr": {
                "engine": "sherpa-onnx-qnn-moonshine",
                "encoder": "asr/libencoder.so",
                "decoder": "asr/libdecoder.so",
                "tokens": "asr/tokens.txt",
                "maxWindowMs": 5000
              },
              "translation": {
                "engine": "nllb-onnx",
                "encoder": "translation/NLLB_encoder.onnx",
                "decoder": "translation/NLLB_decoder.onnx",
                "cacheInitializer": "translation/NLLB_cache_initializer.onnx",
                "embedAndLmHead": "translation/NLLB_embed_and_lm_head.onnx",
                "tokenizer": "translation/sentencepiece_bpe.model"
              },
              "files": {
                ${MODEL_FILES.entries.joinToString(",\n") { (path, bytes) ->
                    "\"$path\": {\"sha256\": \"${digests.getValue(path)}\", \"sizeBytes\": ${bytes.size}}"
                }}
              }
            }
        """.trimIndent().toByteArray()
        return zipOf(MODEL_FILES + ("manifest.json" to manifest))
    }

    private fun zipOf(files: Map<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            files.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    companion object {
        private val MODEL_FILES = linkedMapOf(
            "asr/libencoder.so" to "encoder".toByteArray(),
            "asr/libdecoder.so" to "decoder".toByteArray(),
            "asr/tokens.txt" to "tokens".toByteArray(),
            "translation/NLLB_encoder.onnx" to "nllb-encoder".toByteArray(),
            "translation/NLLB_decoder.onnx" to "nllb-decoder".toByteArray(),
            "translation/NLLB_cache_initializer.onnx" to "nllb-cache".toByteArray(),
            "translation/NLLB_embed_and_lm_head.onnx" to "nllb-head".toByteArray(),
            "translation/sentencepiece_bpe.model" to "tokenizer".toByteArray()
        )
    }
}
