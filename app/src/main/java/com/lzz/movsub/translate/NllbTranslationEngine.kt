package com.lzz.movsub.translate

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.lzz.movsub.model.InstalledModelPack
import com.lzz.movsub.model.ModelPackManifest
import com.lzz.movsub.session.SourceLanguage
import nie.translator.rtranslator.voice_translation.neural_networks.translation.Tokenizer
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer

data class OfflineTranslationResult(
    val source: String,
    val translated: String,
    val language: SourceLanguage,
    val inferenceMs: Long,
    val cached: Boolean
)

object NllbLanguageCodes {
    fun forSource(language: SourceLanguage): String = when (language) {
        SourceLanguage.JAPANESE -> "jpn_Jpan"
        SourceLanguage.ENGLISH -> "eng_Latn"
        SourceLanguage.CHINESE -> throw IllegalArgumentException("Chinese recognition does not need translation")
        SourceLanguage.AUTO -> throw IllegalArgumentException("A detected source language is required")
    }
}

class TranslationMemory(private val capacity: Int = 512) {
    private val values = object : LinkedHashMap<String, String>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > capacity
    }

    @Synchronized fun get(language: SourceLanguage, text: String): String? =
        values[key(language, text)]

    @Synchronized fun put(language: SourceLanguage, text: String, translated: String) {
        values[key(language, text)] = translated
    }

    private fun key(language: SourceLanguage, text: String): String =
        "${language.code}\u0000${text.trim().replace(Regex("\\s+"), " ")}"
}

class NllbTranslationEngine private constructor(
    private val defaultLanguage: SourceLanguage,
    private val environment: OrtEnvironment,
    private val tokenizer: Tokenizer,
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val cacheInitializer: OrtSession,
    private val embedAndLmHead: OrtSession,
    private val memory: TranslationMemory
) : AutoCloseable {
    fun translate(
        text: String,
        sourceLanguage: SourceLanguage = defaultLanguage
    ): OfflineTranslationResult {
        val normalized = text.trim()
        if (normalized.isEmpty()) return OfflineTranslationResult(text, "", sourceLanguage, 0, false)
        memory.get(sourceLanguage, normalized)?.let {
            return OfflineTranslationResult(text, it, sourceLanguage, 0, true)
        }

        val startedAt = System.nanoTime()
        val sourceCode = NllbLanguageCodes.forSource(sourceLanguage)
        val targetCode = "zho_Hans"
        val input = tokenizer.tokenize(sourceCode, targetCode, normalized)
        require(input.inputIDs.size <= MAX_INPUT_TOKENS) { "Translation input is too long" }
        val outputIds = decode(input.inputIDs, input.attentionMask, targetCode)
        val translated = tokenizer.decode(outputIds.toIntArray()).trim()
        memory.put(sourceLanguage, normalized, translated)
        return OfflineTranslationResult(
            source = text,
            translated = translated,
            language = sourceLanguage,
            inferenceMs = (System.nanoTime() - startedAt) / 1_000_000L,
            cached = false
        )
    }

    private fun decode(inputIds: IntArray, attentionMask: IntArray, targetCode: String): List<Int> {
        longTensor(inputIds).use { inputIdsTensor ->
            longTensor(attentionMask).use { attentionTensor ->
                floatZeros(longArrayOf(1L, 1L, HIDDEN_SIZE.toLong())).use { emptyPreLogits ->
                    boolTensor(false).use { useLmHeadFalse ->
                        val embedInputs = mapOf(
                            "input_ids" to inputIdsTensor,
                            "pre_logits" to emptyPreLogits,
                            "use_lm_head" to useLmHeadFalse
                        )
                        embedAndLmHead.run(embedInputs, setOf("embed_matrix")).use { embedResult ->
                            val encoderInputs = mapOf(
                                "input_ids" to inputIdsTensor,
                                "attention_mask" to attentionTensor,
                                "embed_matrix" to embedResult.tensor("embed_matrix")
                            )
                            encoder.run(encoderInputs).use { encoderResult ->
                                return decodeTokens(
                                    encoderResult.tensor("last_hidden_state"),
                                    attentionTensor,
                                    inputIds.size,
                                    targetCode
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun decodeTokens(
        encoderHidden: OnnxTensor,
        attentionMask: OnnxTensor,
        inputLength: Int,
        targetCode: String
    ): List<Int> {
        cacheInitializer.run(mapOf("encoder_hidden_states" to encoderHidden)).use { initializedCache ->
            floatZeros(longArrayOf(1L, 1L, HIDDEN_SIZE.toLong())).use { emptyPreLogits ->
                longZeros(longArrayOf(1L, 2L)).use { emptyInputIds ->
                    floatZeros(longArrayOf(1L, HEADS.toLong(), 0L, HEAD_SIZE.toLong())).use { emptyDecoderPast ->
                        val output = mutableListOf<Int>()
                        var currentToken = DECODER_START_TOKEN
                        var previous: OrtSession.Result? = null
                        val maxTokens = (inputLength * 8).coerceIn(12, MAX_OUTPUT_TOKENS)
                        try {
                            repeat(maxTokens) { step ->
                                longTensor(intArrayOf(currentToken)).use { currentIds ->
                                    boolTensor(false).use { embedOnly ->
                                        embedAndLmHead.run(
                                            mapOf(
                                                "input_ids" to currentIds,
                                                "pre_logits" to emptyPreLogits,
                                                "use_lm_head" to embedOnly
                                            ),
                                            setOf("embed_matrix")
                                        ).use { tokenEmbedding ->
                                            val decoderInputs = mutableMapOf<String, OnnxTensor>(
                                                "input_ids" to currentIds,
                                                "encoder_attention_mask" to attentionMask,
                                                "embed_matrix" to tokenEmbedding.tensor("embed_matrix")
                                            )
                                            repeat(LAYERS) { layer ->
                                                decoderInputs["past_key_values.$layer.decoder.key"] =
                                                    previous?.tensor("present.$layer.decoder.key") ?: emptyDecoderPast
                                                decoderInputs["past_key_values.$layer.decoder.value"] =
                                                    previous?.tensor("present.$layer.decoder.value") ?: emptyDecoderPast
                                                decoderInputs["past_key_values.$layer.encoder.key"] =
                                                    initializedCache.tensor("present.$layer.encoder.key")
                                                decoderInputs["past_key_values.$layer.encoder.value"] =
                                                    initializedCache.tensor("present.$layer.encoder.value")
                                            }
                                            val next = decoder.run(decoderInputs)
                                            previous?.close()
                                            previous = next
                                        }
                                    }
                                }

                                boolTensor(true).use { lmHeadOnly ->
                                    embedAndLmHead.run(
                                        mapOf(
                                            "input_ids" to emptyInputIds,
                                            "pre_logits" to requireNotNull(previous).tensor("pre_logits"),
                                            "use_lm_head" to lmHeadOnly
                                        ),
                                        setOf("logits")
                                    ).use { logitsResult ->
                                        val logits = logitsResult.tensor("logits").value as Array<Array<FloatArray>>
                                        val next = logits[0][0].indices.maxBy { logits[0][0][it] }
                                        output += next
                                        if (next == tokenizer.PieceToID("</s>")) return output
                                        currentToken = if (step == 0) tokenizer.getLanguageID(targetCode) else next
                                    }
                                }
                            }
                            return output
                        } finally {
                            previous?.close()
                        }
                    }
                }
            }
        }
    }

    private fun longTensor(values: IntArray): OnnxTensor = OnnxTensor.createTensor(
        environment,
        LongBuffer.wrap(values.map(Int::toLong).toLongArray()),
        longArrayOf(1, values.size.toLong())
    )

    private fun longZeros(shape: LongArray): OnnxTensor = OnnxTensor.createTensor(
        environment,
        ByteBuffer.allocateDirect(shape.product().toInt() * Long.SIZE_BYTES).asLongBuffer(),
        shape
    )

    private fun floatZeros(shape: LongArray): OnnxTensor = OnnxTensor.createTensor(
        environment,
        FloatBuffer.allocate(shape.product().toInt()),
        shape
    )

    private fun boolTensor(value: Boolean): OnnxTensor = OnnxTensor.createTensor(
        environment,
        ByteBuffer.wrap(byteArrayOf(if (value) 1 else 0)),
        longArrayOf(1),
        OnnxJavaType.BOOL
    )

    override fun close() {
        decoder.close()
        encoder.close()
        cacheInitializer.close()
        embedAndLmHead.close()
    }

    companion object {
        fun create(pack: InstalledModelPack, memory: TranslationMemory = TranslationMemory()): NllbTranslationEngine {
            require(pack.manifest.translation.engine == ModelPackManifest.TRANSLATION_ENGINE)
            val model = pack.manifest.translation
            val environment = OrtEnvironment.getEnvironment()
            fun session(path: String): OrtSession {
                val options = OrtSession.SessionOptions().apply {
                    setMemoryPatternOptimization(false)
                    setCPUArenaAllocator(false)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
                }
                return options.use { environment.createSession(pack.file(path).absolutePath, it) }
            }
            return NllbTranslationEngine(
                defaultLanguage = pack.manifest.language,
                environment = environment,
                tokenizer = Tokenizer(pack.file(model.tokenizer).absolutePath, Tokenizer.NLLB),
                encoder = session(model.encoder),
                decoder = session(model.decoder),
                cacheInitializer = session(model.cacheInitializer),
                embedAndLmHead = session(model.embedAndLmHead),
                memory = memory
            )
        }

        private const val LAYERS = 12
        private const val HEADS = 16
        private const val HEAD_SIZE = 64
        private const val HIDDEN_SIZE = 1024
        private const val DECODER_START_TOKEN = 2
        private const val MAX_INPUT_TOKENS = 200
        private const val MAX_OUTPUT_TOKENS = 160
    }
}

private fun OrtSession.Result.tensor(name: String): OnnxTensor = get(name).orElseThrow {
    IllegalStateException("Missing ONNX output: $name")
} as OnnxTensor

private fun LongArray.product(): Long = fold(1L, Long::times)
