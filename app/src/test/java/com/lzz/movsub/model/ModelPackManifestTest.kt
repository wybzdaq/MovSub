package com.lzz.movsub.model

import com.lzz.movsub.session.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPackManifestTest {
    @Test
    fun parsesAValidJapaneseV1Manifest() {
        val manifest = ModelPackManifest.parse(validManifestJson())

        assertEquals(1, manifest.schemaVersion)
        assertEquals("movsub-ja-v1", manifest.packId)
        assertEquals(SourceLanguage.JAPANESE, manifest.language)
        assertEquals("sherpa-onnx-qnn-moonshine", manifest.asr.engine)
        assertEquals("nllb-onnx", manifest.translation.engine)
        assertEquals(5_000, manifest.asr.maxWindowMs)
        assertEquals(8, manifest.files.size)
        assertTrue(manifest.requiredPaths.all(manifest.files::containsKey))
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsUnsupportedSchema() {
        ModelPackManifest.parse(validManifestJson().replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"))
    }

    @Test
    fun parsesAutomaticSenseVoiceManifest() {
        val manifest = ModelPackManifest.parse(automaticSenseVoiceManifestJson())

        assertEquals(SourceLanguage.AUTO, manifest.language)
        assertEquals(ModelPackManifest.ASR_ENGINE_SENSE_VOICE, manifest.asr.engine)
        assertEquals("asr/libmodel.so", manifest.asr.model)
        assertEquals(setOf("asr/libmodel.so", "asr/tokens.txt"), manifest.asr.requiredPaths)
        assertTrue(manifest.requiredPaths.all(manifest.files::containsKey))
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsUnknownAsrEngine() {
        ModelPackManifest.parse(validManifestJson().replace("sherpa-onnx-qnn-moonshine", "whisper-cloud"))
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsAutomaticLanguageWithMoonshine() {
        ModelPackManifest.parse(validManifestJson().replace("\"language\": \"ja\"", "\"language\": \"auto\""))
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsMalformedSha256() {
        ModelPackManifest.parse(validManifestJson().replace(SHA_A, "abc123"))
    }

    @Test(expected = ModelPackValidationException::class)
    fun rejectsARequiredFileMissingFromDigestMap() {
        val withoutTokensDigest = validManifestJson().replace(
            "    \"asr/tokens.txt\": {\"sha256\": \"$SHA_C\", \"sizeBytes\": 3},\n",
            ""
        )

        ModelPackManifest.parse(withoutTokensDigest)
    }

    private fun validManifestJson(): String = """
        {
          "schemaVersion": 1,
          "packId": "movsub-ja-v1",
          "language": "ja",
          "version": "1.0.0",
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
            "asr/libencoder.so": {"sha256": "$SHA_A", "sizeBytes": 1},
            "asr/libdecoder.so": {"sha256": "$SHA_B", "sizeBytes": 2},
            "asr/tokens.txt": {"sha256": "$SHA_C", "sizeBytes": 3},
            "translation/NLLB_encoder.onnx": {"sha256": "$SHA_D", "sizeBytes": 4},
            "translation/NLLB_decoder.onnx": {"sha256": "$SHA_E", "sizeBytes": 5},
            "translation/NLLB_cache_initializer.onnx": {"sha256": "$SHA_F", "sizeBytes": 6},
            "translation/NLLB_embed_and_lm_head.onnx": {"sha256": "$SHA_A", "sizeBytes": 7},
            "translation/sentencepiece_bpe.model": {"sha256": "$SHA_B", "sizeBytes": 8}
          }
        }
    """.trimIndent()

    private fun automaticSenseVoiceManifestJson(): String = """
        {
          "schemaVersion": 1,
          "packId": "movsub-auto-v1",
          "language": "auto",
          "version": "1.0.0",
          "asr": {
            "engine": "sherpa-onnx-qnn-sense-voice",
            "model": "asr/libmodel.so",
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
            "asr/libmodel.so": {"sha256": "$SHA_A", "sizeBytes": 1},
            "asr/tokens.txt": {"sha256": "$SHA_C", "sizeBytes": 3},
            "translation/NLLB_encoder.onnx": {"sha256": "$SHA_D", "sizeBytes": 4},
            "translation/NLLB_decoder.onnx": {"sha256": "$SHA_E", "sizeBytes": 5},
            "translation/NLLB_cache_initializer.onnx": {"sha256": "$SHA_F", "sizeBytes": 6},
            "translation/NLLB_embed_and_lm_head.onnx": {"sha256": "$SHA_A", "sizeBytes": 7},
            "translation/sentencepiece_bpe.model": {"sha256": "$SHA_B", "sizeBytes": 8}
          }
        }
    """.trimIndent()

    companion object {
        private const val SHA_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        private const val SHA_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        private const val SHA_C = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
        private const val SHA_D = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
        private const val SHA_E = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
        private const val SHA_F = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"
    }
}
