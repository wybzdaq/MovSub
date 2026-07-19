package com.lzz.movsub.model

import com.lzz.movsub.session.SourceLanguage
import java.io.File
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

sealed interface ModelInstallResult {
    data class Success(val pack: InstalledModelPack) : ModelInstallResult

    data class Failure(
        val message: String,
        val previousPack: InstalledModelPack?
    ) : ModelInstallResult
}

class ModelPackInstaller(
    private val modelPacksRoot: File
) {
    fun install(input: InputStream): ModelInstallResult {
        modelPacksRoot.mkdirs()
        val staging = File(modelPacksRoot, ".staging-${UUID.randomUUID()}")
        val previousByLanguage = SourceLanguage.entries.associateWith(::activePack)
        var installingLanguage: SourceLanguage? = null

        return try {
            staging.mkdirs()
            extract(input, staging)
            val manifestFile = File(staging, MANIFEST_NAME)
            requirePack(manifestFile.isFile) { "Model pack is missing $MANIFEST_NAME" }
            requirePack(manifestFile.length() in 1..MAX_MANIFEST_BYTES) { "Manifest is empty or too large" }

            val manifest = ModelPackManifest.parse(manifestFile.readText(Charsets.UTF_8))
            installingLanguage = manifest.language
            verifyFiles(staging, manifest)
            val destination = activateInstalledDirectory(staging, manifest)
            val installed = InstalledModelPack(destination, manifest)
            writeActiveMarker(installed)
            ModelInstallResult.Success(installed)
        } catch (error: Exception) {
            staging.deleteRecursively()
            ModelInstallResult.Failure(
                message = error.message ?: "Model pack installation failed",
                previousPack = installingLanguage?.let(previousByLanguage::get)
            )
        }
    }

    fun activePack(language: SourceLanguage): InstalledModelPack? {
        val marker = activeMarker(language)
        if (!marker.isFile) return null
        val directoryName = marker.readText(Charsets.UTF_8).trim()
        if (!SAFE_DIRECTORY_NAME.matches(directoryName)) return null

        val directory = File(installedRoot(), directoryName)
        val rootCanonical = installedRoot().canonicalFile
        val directoryCanonical = directory.canonicalFile
        if (directoryCanonical.parentFile != rootCanonical || !directoryCanonical.isDirectory) return null

        return readInstalledPack(directoryCanonical, language)
    }

    fun installedPacks(language: SourceLanguage): List<InstalledModelPack> {
        val root = installedRoot().canonicalFile
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            .orEmpty()
            .filter(File::isDirectory)
            .mapNotNull { directory ->
                val canonical = runCatching { directory.canonicalFile }.getOrNull() ?: return@mapNotNull null
                if (canonical.parentFile != root) return@mapNotNull null
                readInstalledPack(canonical, language)
            }
    }

    private fun readInstalledPack(directory: File, language: SourceLanguage): InstalledModelPack? {
        return runCatching {
            val manifest = ModelPackManifest.parse(
                File(directory, MANIFEST_NAME).readText(Charsets.UTF_8)
            )
            if (manifest.language != language) return null
            verifyInstalledFilesFast(directory, manifest)
            InstalledModelPack(directory, manifest)
        }.getOrNull()
    }

    private fun verifyInstalledFilesFast(root: File, manifest: ModelPackManifest) {
        manifest.files.forEach { (relativePath, expected) ->
            val file = File(root, ZipEntryValidator.validate(relativePath))
            requirePack(file.isFile) { "Missing model file: $relativePath" }
            requirePack(file.length() == expected.sizeBytes) { "Size mismatch: $relativePath" }
        }

        val allowed = manifest.files.keys + MANIFEST_NAME + NOTICE_NAME
        root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .forEach { relativePath ->
                requirePack(relativePath in allowed) { "Unexpected file in model pack: $relativePath" }
            }
    }

    private fun extract(input: InputStream, staging: File) {
        val stagingCanonical = staging.canonicalFile
        val seen = mutableSetOf<String>()
        var entryCount = 0
        var totalBytes = 0L

        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount += 1
                requirePack(entryCount <= MAX_ENTRY_COUNT) { "Model pack has too many entries" }

                if (entry.isDirectory) {
                    ZipEntryValidator.validate(entry.name.removeSuffix("/"))
                    zip.closeEntry()
                    continue
                }

                val relativePath = ZipEntryValidator.validate(entry.name)
                requirePack(seen.add(relativePath)) { "Duplicate ZIP entry: $relativePath" }
                val output = File(stagingCanonical, relativePath).canonicalFile
                requirePack(output.path.startsWith(stagingCanonical.path + File.separator)) {
                    "ZIP entry escapes model root: $relativePath"
                }

                output.parentFile?.mkdirs()
                output.outputStream().buffered().use { sink ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        totalBytes += read
                        requirePack(totalBytes <= MAX_PACK_BYTES) { "Model pack exceeds size limit" }
                        sink.write(buffer, 0, read)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun verifyFiles(root: File, manifest: ModelPackManifest) {
        manifest.files.forEach { (relativePath, expected) ->
            val file = File(root, ZipEntryValidator.validate(relativePath))
            requirePack(file.isFile) { "Missing model file: $relativePath" }
            requirePack(file.length() == expected.sizeBytes) { "Size mismatch: $relativePath" }
            requirePack(file.sha256() == expected.sha256) { "SHA-256 mismatch: $relativePath" }
        }

        val allowed = manifest.files.keys + MANIFEST_NAME + NOTICE_NAME
        root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .forEach { relativePath ->
                requirePack(relativePath in allowed) { "Unexpected file in model pack: $relativePath" }
            }
    }

    private fun activateInstalledDirectory(
        staging: File,
        manifest: ModelPackManifest
    ): File {
        val installedRoot = installedRoot().apply { mkdirs() }
        val manifestHash = File(staging, MANIFEST_NAME).sha256().take(12)
        val directoryName = "${manifest.packId}-${manifest.version}-$manifestHash"
        requirePack(SAFE_DIRECTORY_NAME.matches(directoryName)) { "Unsafe installed directory name" }
        val destination = File(installedRoot, directoryName)

        if (destination.exists()) {
            requirePack(destination.isDirectory) { "Installed pack path is not a directory" }
            val existingManifest = ModelPackManifest.parse(
                File(destination, MANIFEST_NAME).readText(Charsets.UTF_8)
            )
            requirePack(existingManifest == manifest) { "Installed pack manifest mismatch" }
            verifyFiles(destination, manifest)
            staging.deleteRecursively()
            return destination
        }
        moveDirectory(staging, destination)
        return destination
    }

    private fun writeActiveMarker(pack: InstalledModelPack) {
        val activeRoot = File(modelPacksRoot, ACTIVE_DIR).apply { mkdirs() }
        val target = activeMarker(pack.manifest.language)
        val temporary = File(activeRoot, ".${target.name}.${UUID.randomUUID()}.tmp")
        temporary.writeText(pack.root.name, Charsets.UTF_8)
        moveFileReplacing(temporary, target)
    }

    private fun installedRoot(): File = File(modelPacksRoot, INSTALLED_DIR)

    private fun activeMarker(language: SourceLanguage): File =
        File(File(modelPacksRoot, ACTIVE_DIR), "${language.code}.active")

    private fun moveDirectory(source: File, target: File) {
        target.parentFile?.mkdirs()
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath())
        }
    }

    private fun moveFileReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        private const val MANIFEST_NAME = "manifest.json"
        private const val NOTICE_NAME = "NOTICE.md"
        private const val INSTALLED_DIR = "installed"
        private const val ACTIVE_DIR = "active"
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val MAX_ENTRY_COUNT = 64
        private const val MAX_MANIFEST_BYTES = 1024 * 1024L
        private const val MAX_PACK_BYTES = 4L * 1024L * 1024L * 1024L
        private val SAFE_DIRECTORY_NAME = Regex("[A-Za-z0-9._-]{3,160}")
    }
}

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun requirePack(condition: Boolean, lazyMessage: () -> String) {
    if (!condition) throw ModelPackValidationException(lazyMessage())
}
