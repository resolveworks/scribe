package works.resolve.scribe

import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.getModelConfig

/** Adapts the catalogue's CPU configs from archive-relative to app-private file paths. */
internal object SherpaPresets {
    private val pathComponent = Regex("[\\w.-]+")

    fun streamingModel(index: Int): SpeechModel = streamingModel {
        checkNotNull(getModelConfig(index)) { "Missing Sherpa preset $index" }
    }

    fun streamingModel(load: () -> OnlineModelConfig): SpeechModel {
        val config = load()
        check(config.provider == "cpu")
        val paths = buildSet {
            config.mapPaths { path ->
                if (path.isNotEmpty()) add(path.trimEnd('/'))
                path
            }
        }
        val id = paths.first().substringBefore('/')
        val files = paths.map { path ->
            val parts = path.split('/')
            check(parts.size >= 2 && parts.first() == id && parts.all(::isPathComponent)) {
                "Invalid Sherpa config path: $path"
            }
            path.substringAfter('/')
        }
        return SpeechModel(id, files) { directory ->
            val installed = load().apply {
                debug = false
                mapPaths { path ->
                    if (path.isEmpty()) return@mapPaths path
                    directory.resolve(path.substringAfter('/')).absolutePath
                }
            }
            OnlineRecognizerConfig(modelConfig = installed)
        }
    }

    private fun isPathComponent(value: String): Boolean =
        value != "." && value != ".." && pathComponent.matches(value)
}

// Only rewrite file fields. The model family, language, decoder settings, and
// other recognizer options remain as supplied by Sherpa.
private fun OnlineModelConfig.mapPaths(path: (String) -> String) {
    transducer.encoder = path(transducer.encoder)
    transducer.decoder = path(transducer.decoder)
    transducer.joiner = path(transducer.joiner)
    paraformer.encoder = path(paraformer.encoder)
    paraformer.decoder = path(paraformer.decoder)
    zipformer2Ctc.model = path(zipformer2Ctc.model)
    neMoCtc.model = path(neMoCtc.model)
    toneCtc.model = path(toneCtc.model)
    tokens = path(tokens)
    bpeVocab = path(bpeVocab)
}
