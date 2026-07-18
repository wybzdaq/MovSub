package com.lzz.movsub.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RealModelPackIntegrationTest {
    @Test
    fun installsAndReopensCompleteModelPackWhenPathIsProvided() {
        val modelPackPath = System.getProperty(MODEL_PACK_PROPERTY)
            ?: System.getenv(MODEL_PACK_ENVIRONMENT)
            ?: ""
        assumeTrue("Provide $MODEL_PACK_PROPERTY or $MODEL_PACK_ENVIRONMENT to run this test", modelPackPath.isNotBlank())
        val modelPack = File(modelPackPath)
        assertTrue("Model pack does not exist: $modelPack", modelPack.isFile)

        val installationRoot = Files.createTempDirectory("movsub-real-model-pack-").toFile()
        try {
            val installer = ModelPackInstaller(installationRoot)
            val result = modelPack.inputStream().use(installer::install)
            assertTrue(result is ModelInstallResult.Success)
            val installed = result as ModelInstallResult.Success

            val active = installer.activePack(installed.pack.manifest.language)
            assertEquals(installed.pack.manifest.language, active?.manifest?.language)
            assertEquals(installed.pack.manifest.files.size, active?.manifest?.files?.size)
        } finally {
            installationRoot.deleteRecursively()
        }
    }

    companion object {
        private const val MODEL_PACK_PROPERTY = "movsub.realModelPack"
        private const val MODEL_PACK_ENVIRONMENT = "MOVSUB_REAL_MODEL_PACK"
    }
}
