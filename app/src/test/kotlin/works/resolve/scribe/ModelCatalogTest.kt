package works.resolve.scribe

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val models = ModelCatalog.models

    @Test
    fun catalogueOffersExactlyTheCuratedStreamingArchives() {
        val expected = checkNotNull(javaClass.getResourceAsStream("/catalog-model-ids.txt"))
            .bufferedReader().use { it.readLines() }
        assertEquals(expected.sorted(), models.map { it.id }.sorted())
        assertTrue(models.all { it.streaming && it.languageTags.isNotEmpty() })
        assertEquals(models.size, models.map { it.name }.toSet().size)
    }

    @Test
    fun multilingualModelsAppearInEachLanguageButNotEachLocale() {
        val nemotron = models.filter { it.id.startsWith("sherpa-onnx-nemotron-3.5-") }
        val expectedLocales = setOf(
            "en-US", "en-GB", "es-US", "es-ES", "fr-FR", "fr-CA", "it-IT", "pt-BR", "pt-PT",
            "nl-NL", "de-DE", "tr-TR", "ru-RU", "ar-AR", "hi-IN", "ja-JP", "ko-KR", "vi-VN", "uk-UA"
        )
        for (model in nemotron) {
            assertEquals(expectedLocales, model.languageTags.toSet())
            assertEquals(15, model.languages.size)
            assertTrue("en" in model.languages)
            assertFalse("en-US" in model.languages)
        }
        assertEquals(20, models.count { "en" in it.languages })
        assertEquals(15, models.count { "cmn" in it.languages })
        val pengCheng = models.single { "id" in it.languages }
        assertEquals(setOf("id", "th"), pengCheng.languages)
    }

    @Test
    fun onlineConfigsResolveAllRequiredGraphsAndTokensIntoInstallDirectory() {
        val directory = File("test-model-dir").absoluteFile
        for (model in models) {
            val config = (model.config(directory) as SherpaConfig.Online).value.modelConfig
            val paths = listOf(
                config.transducer.encoder,
                config.transducer.decoder,
                config.transducer.joiner,
                config.zipformer2Ctc.model,
                config.tokens
            ).filter { it.isNotEmpty() }
            assertEquals(model.id, "cpu", config.provider)
            assertFalse(model.id, config.debug)
            assertEquals(
                model.id,
                model.files.map {
                    directory.resolve(it).path
                }.toSet(),
                paths.toSet()
            )
            assertTrue(model.id, "tokens.txt" in model.files)
            if (model.id.startsWith("sherpa-onnx-x-asr-")) {
                assertEquals("zipformer2", config.modelType)
                assertEquals(directory.resolve("decoder.onnx").path, config.transducer.decoder)
            }
            if (model.id.contains("ctc-zh-xlarge")) {
                val precision = if (model.id.contains("-int8-")) "int8" else "fp16"
                assertEquals(
                    directory.resolve("model.$precision.onnx").path,
                    config.zipformer2Ctc.model
                )
            }
        }
    }

    @Test
    fun existingSelectionIdsResolveWithoutAddingLegacyModelsToCatalogue() {
        for (model in models) assertSame(model, ModelCatalog.find(model.id))
        val legacyOffline = ModelCatalog.legacyModels.first { !it.streaming }
        assertSame(legacyOffline, ModelCatalog.find(legacyOffline.id))
        assertTrue(legacyOffline.languages.isEmpty())
        assertFalse(models.any { it.id == legacyOffline.id })
        assertNull(ModelCatalog.find("unrecognized-model"))
    }
}
