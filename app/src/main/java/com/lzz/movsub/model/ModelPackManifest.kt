package com.lzz.movsub.model

import com.lzz.movsub.session.SourceLanguage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

class ModelPackValidationException(
    message: String,
    cause: Throwable? = null
) : IllegalArgumentException(message, cause)

data class ModelFileDigest(
    val sha256: String,
    val sizeBytes: Long
)

data class AsrModelManifest(
    val engine: String,
    val encoder: String? = null,
    val decoder: String? = null,
    val model: String? = null,
    val contextBinary: String? = null,
    val tokens: String? = null,
    val encoderAdaptor: String? = null,
    val llm: String? = null,
    val embedding: String? = null,
    val tokenizer: String? = null,
    val maxWindowMs: Int
) {
    val requiredPaths: Set<String>
        get() = when (engine) {
            ModelPackManifest.ASR_ENGINE_MOONSHINE -> setOf(
                requireNotNull(encoder),
                requireNotNull(decoder),
                requireNotNull(tokens)
            )
            ModelPackManifest.ASR_ENGINE_SENSE_VOICE -> setOf(
                requireNotNull(model ?: contextBinary),
                requireNotNull(tokens)
            )
            ModelPackManifest.ASR_ENGINE_FUNASR_NANO -> setOf(
                requireNotNull(encoderAdaptor),
                requireNotNull(llm),
                requireNotNull(embedding)
            )
            else -> emptySet()
        }
}

data class TranslationModelManifest(
    val engine: String,
    val encoder: String,
    val decoder: String,
    val cacheInitializer: String,
    val embedAndLmHead: String,
    val tokenizer: String
)

data class ModelPackManifest(
    val schemaVersion: Int,
    val packId: String,
    val language: SourceLanguage,
    val version: String,
    val asr: AsrModelManifest,
    val translation: TranslationModelManifest,
    val files: Map<String, ModelFileDigest>
) {
    val requiredPaths: Set<String>
        get() = asr.requiredPaths + setOf(
            translation.encoder,
            translation.decoder,
            translation.cacheInitializer,
            translation.embedAndLmHead,
            translation.tokenizer
        )

    fun validate(): ModelPackManifest {
        requireValid(schemaVersion == SCHEMA_VERSION) { "Unsupported schemaVersion: $schemaVersion" }
        requireValid(PACK_ID.matches(packId)) { "Invalid packId: $packId" }
        requireValid(version.isNotBlank()) { "version is required" }
        requireValid(asr.engine in SUPPORTED_ASR_ENGINES) { "Unsupported ASR engine: ${asr.engine}" }
        when (asr.engine) {
            ASR_ENGINE_MOONSHINE -> {
                requireValid(language != SourceLanguage.AUTO) {
                    "Moonshine model packs must declare ja or en because Moonshine cannot detect language"
                }
                requireValid(!asr.encoder.isNullOrBlank() && !asr.decoder.isNullOrBlank()) {
                    "Moonshine encoder and decoder are required"
                }
            }
            ASR_ENGINE_SENSE_VOICE -> requireValid(
                listOf(asr.model, asr.contextBinary).count { !it.isNullOrBlank() } == 1 && !asr.tokens.isNullOrBlank()
            ) {
                "SenseVoice requires exactly one compiler model or precompiled context binary and tokens"
            }
            ASR_ENGINE_FUNASR_NANO -> requireValid(
                !asr.encoderAdaptor.isNullOrBlank() &&
                    !asr.llm.isNullOrBlank() &&
                    !asr.embedding.isNullOrBlank() &&
                    !asr.tokenizer.isNullOrBlank()
            ) {
                "FunASR Nano requires encoderAdaptor, llm, embedding and tokenizer"
            }
        }
        requireValid(translation.engine == TRANSLATION_ENGINE) {
            "Unsupported translation engine: ${translation.engine}"
        }
        requireValid(asr.maxWindowMs in 500..30_000) { "Invalid ASR maxWindowMs" }

        val normalizedFiles = files.mapKeys { (path, _) ->
            val normalized = ZipEntryValidator.validate(path)
            requireValid(normalized == path) { "Manifest paths must use canonical '/' separators: $path" }
            normalized
        }
        requireValid(normalizedFiles.size == files.size) { "Duplicate file path" }
        normalizedFiles.forEach { (path, digest) ->
            requireValid(SHA256.matches(digest.sha256)) { "Invalid SHA-256 for $path" }
            requireValid(digest.sizeBytes > 0L) { "Invalid size for $path" }
        }

        requiredPaths.forEach { path ->
            val normalized = ZipEntryValidator.validate(path)
            requireValid(normalized == path) { "Required path is not canonical: $path" }
            requireValid(files.containsKey(path)) { "Missing digest for required file: $path" }
        }
        return this
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val ASR_ENGINE_MOONSHINE = "sherpa-onnx-qnn-moonshine"
        const val ASR_ENGINE_SENSE_VOICE = "sherpa-onnx-qnn-sense-voice"
        const val ASR_ENGINE_FUNASR_NANO = "sherpa-onnx-cpu-funasr-nano"
        const val ASR_ENGINE = ASR_ENGINE_MOONSHINE
        const val TRANSLATION_ENGINE = "nllb-onnx"
        val SUPPORTED_ASR_ENGINES = setOf(ASR_ENGINE_MOONSHINE, ASR_ENGINE_SENSE_VOICE, ASR_ENGINE_FUNASR_NANO)

        private val PACK_ID = Regex("[a-z0-9][a-z0-9._-]{2,63}")
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun parse(json: String): ModelPackManifest {
            try {
                val root = Json.parseToJsonElement(json).jsonObject
                val asrJson = root.requiredObject("asr")
                val translationJson = root.requiredObject("translation")
                val filesJson = root.requiredObject("files")

                val manifest = ModelPackManifest(
                    schemaVersion = root.requiredInt("schemaVersion"),
                    packId = root.requiredString("packId"),
                    language = SourceLanguage.fromCode(root.requiredString("language")),
                    version = root.requiredString("version"),
                    asr = AsrModelManifest(
                        engine = asrJson.requiredString("engine"),
                        encoder = asrJson.optionalString("encoder"),
                        decoder = asrJson.optionalString("decoder"),
                        model = asrJson.optionalString("model"),
                        contextBinary = asrJson.optionalString("contextBinary"),
                        tokens = asrJson.optionalString("tokens"),
                        encoderAdaptor = asrJson.optionalString("encoderAdaptor"),
                        llm = asrJson.optionalString("llm"),
                        embedding = asrJson.optionalString("embedding"),
                        tokenizer = asrJson.optionalString("tokenizer"),
                        maxWindowMs = asrJson.requiredInt("maxWindowMs")
                    ),
                    translation = TranslationModelManifest(
                        engine = translationJson.requiredString("engine"),
                        encoder = translationJson.requiredString("encoder"),
                        decoder = translationJson.requiredString("decoder"),
                        cacheInitializer = translationJson.requiredString("cacheInitializer"),
                        embedAndLmHead = translationJson.requiredString("embedAndLmHead"),
                        tokenizer = translationJson.requiredString("tokenizer")
                    ),
                    files = filesJson.mapValues { (path, element) ->
                        val file = element.asObject("files.$path")
                        ModelFileDigest(
                            sha256 = file.requiredString("sha256"),
                            sizeBytes = file.requiredLong("sizeBytes")
                        )
                    }
                )
                return manifest.validate()
            } catch (error: ModelPackValidationException) {
                throw error
            } catch (error: Exception) {
                throw ModelPackValidationException("Invalid model-pack manifest", error)
            }
        }
    }
}

data class InstalledModelPack(
    val root: File,
    val manifest: ModelPackManifest
) {
    fun file(relativePath: String): File = File(root, ZipEntryValidator.validate(relativePath))
}

object ZipEntryValidator {
    private val WINDOWS_ABSOLUTE = Regex("^[A-Za-z]:.*")

    fun validate(entryName: String): String {
        val normalized = entryName.replace('\\', '/')
        requireValid(normalized.isNotBlank()) { "ZIP entry path is empty" }
        requireValid(!normalized.startsWith('/')) { "Absolute ZIP path is forbidden: $entryName" }
        requireValid(!WINDOWS_ABSOLUTE.matches(normalized)) { "Absolute ZIP path is forbidden: $entryName" }
        requireValid(!normalized.endsWith('/')) { "File entry must not end with '/': $entryName" }

        val segments = normalized.split('/')
        requireValid(segments.all { it.isNotEmpty() && it != "." && it != ".." }) {
            "Unsafe ZIP entry path: $entryName"
        }
        return segments.joinToString("/")
    }
}

private fun requireValid(condition: Boolean, lazyMessage: () -> String) {
    if (!condition) throw ModelPackValidationException(lazyMessage())
}

private fun JsonObject.requiredElement(name: String): JsonElement =
    get(name) ?: throw ModelPackValidationException("Missing field: $name")

private fun JsonObject.requiredObject(name: String): JsonObject =
    requiredElement(name).asObject(name)

private fun JsonElement.asObject(name: String): JsonObject =
    this as? JsonObject ?: throw ModelPackValidationException("Field must be an object: $name")

private fun JsonObject.requiredString(name: String): String =
    runCatching { requiredElement(name).jsonPrimitive.content }
        .getOrElse { throw ModelPackValidationException("Field must be a string: $name", it) }
    .also { requireValid(it.isNotBlank()) { "Field is blank: $name" } }

private fun JsonObject.optionalString(name: String): String? =
    get(name)?.let { element ->
        runCatching { element.jsonPrimitive.content }
            .getOrElse { throw ModelPackValidationException("Field must be a string: $name", it) }
            .also { requireValid(it.isNotBlank()) { "Field is blank: $name" } }
    }

private fun JsonObject.requiredInt(name: String): Int =
    runCatching { requiredElement(name).jsonPrimitive.content.toInt() }
        .getOrElse { throw ModelPackValidationException("Field must be an integer: $name", it) }

private fun JsonObject.requiredLong(name: String): Long =
    runCatching { requiredElement(name).jsonPrimitive.content.toLong() }
        .getOrElse { throw ModelPackValidationException("Field must be a long: $name", it) }
