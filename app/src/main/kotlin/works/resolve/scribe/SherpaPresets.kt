package works.resolve.scribe

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.getModelConfig
import com.k2fsa.sherpa.onnx.getOfflineModelConfig
import com.k2fsa.sherpa.onnx.getVadModelConfig

/** Adapts the Android AAR's presets from asset-relative to app-private file paths. */
internal object SherpaPresets {
    private val pathComponent = Regex("[\\w.-]+")

    // Only for recognizing installations made before the curated catalogue.
    val legacyModels: List<SpeechModel> by lazy {
        (presets(::online) + presets(::offline))
            // Some archives have both full-precision and int8 presets; prefer int8 on mobile.
            .sortedByDescending { model -> model.files.count { it.endsWith(".int8.onnx") } }
            .distinctBy { it.id }
            .sortedWith(compareBy<SpeechModel> { !it.streaming }.thenBy { it.id })
            .toList()
    }

    fun streamingModel(index: Int): SpeechModel = streamingModel {
        checkNotNull(getModelConfig(index))
    }

    fun streamingModel(load: () -> OnlineModelConfig): SpeechModel {
        fun config() = onlineConfig(load())
        return checkNotNull(model(config(), ::config))
    }

    fun sileroVad() = checkNotNull(getVadModelConfig(0))

    private fun online(index: Int): SherpaConfig? = getModelConfig(index)?.let(::onlineConfig)

    private fun onlineConfig(config: OnlineModelConfig): SherpaConfig.Online {
        config.debug = false
        return SherpaConfig.Online(OnlineRecognizerConfig(modelConfig = config))
    }

    private fun offline(index: Int): SherpaConfig? = getOfflineModelConfig(index)?.let { config ->
        config.debug = false
        SherpaConfig.Offline(OfflineRecognizerConfig(modelConfig = config))
    }

    // In the pinned AAR, ordinary presets are consecutive from zero. The separate
    // hardware-specific ranges after the first missing index are not supported.
    private fun presets(load: (Int) -> SherpaConfig?): Sequence<SpeechModel> =
        generateSequence(0) { it + 1 }
            .map { index -> index to load(index) }
            .takeWhile { (_, config) -> config != null }
            .mapNotNull { (index, config) ->
                model(checkNotNull(config)) { checkNotNull(load(index)) }
            }

    private fun model(preset: SherpaConfig, load: () -> SherpaConfig): SpeechModel? {
        if (preset.provider != "cpu") return null
        val paths = buildSet {
            preset.mapPaths { path ->
                if (path.isNotEmpty()) add(path.trimEnd('/'))
                path
            }
        }
        val id = paths.firstOrNull()?.substringBefore('/') ?: return null
        val files = paths.map { path ->
            val parts = path.split('/')
            if (parts.size < 2 || parts.first() != id || parts.any { !isPathComponent(it) }) {
                return null
            }
            path.substringAfter('/')
        }
        return SpeechModel(id, files, streaming = preset is SherpaConfig.Online) { directory ->
            load().apply {
                mapPaths { path ->
                    if (path.isEmpty()) return@mapPaths path
                    directory.resolve(path.substringAfter('/')).absolutePath
                }
            }
        }
    }

    private fun isPathComponent(value: String): Boolean =
        value != "." && value != ".." && pathComponent.matches(value)
}

private val SherpaConfig.provider: String
    get() = when (this) {
        is SherpaConfig.Online -> value.modelConfig.provider
        is SherpaConfig.Offline -> value.modelConfig.provider
    }

private fun SherpaConfig.mapPaths(path: (String) -> String) {
    when (this) {
        is SherpaConfig.Online -> value.modelConfig.mapPaths(path)
        is SherpaConfig.Offline -> value.modelConfig.mapPaths(path)
    }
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

private fun OfflineModelConfig.mapPaths(path: (String) -> String) {
    transducer.encoder = path(transducer.encoder)
    transducer.decoder = path(transducer.decoder)
    transducer.joiner = path(transducer.joiner)
    paraformer.model = path(paraformer.model)
    whisper.encoder = path(whisper.encoder)
    whisper.decoder = path(whisper.decoder)
    fireRedAsr.encoder = path(fireRedAsr.encoder)
    fireRedAsr.decoder = path(fireRedAsr.decoder)
    moonshine.preprocessor = path(moonshine.preprocessor)
    moonshine.encoder = path(moonshine.encoder)
    moonshine.uncachedDecoder = path(moonshine.uncachedDecoder)
    moonshine.cachedDecoder = path(moonshine.cachedDecoder)
    moonshine.mergedDecoder = path(moonshine.mergedDecoder)
    nemo.model = path(nemo.model)
    senseVoice.model = path(senseVoice.model)
    dolphin.model = path(dolphin.model)
    zipformerCtc.model = path(zipformerCtc.model)
    wenetCtc.model = path(wenetCtc.model)
    omnilingual.model = path(omnilingual.model)
    medasr.model = path(medasr.model)
    funasrNano.encoderAdaptor = path(funasrNano.encoderAdaptor)
    funasrNano.llm = path(funasrNano.llm)
    funasrNano.embedding = path(funasrNano.embedding)
    funasrNano.tokenizer = path(funasrNano.tokenizer)
    qwen3Asr.convFrontend = path(qwen3Asr.convFrontend)
    qwen3Asr.encoder = path(qwen3Asr.encoder)
    qwen3Asr.decoder = path(qwen3Asr.decoder)
    qwen3Asr.tokenizer = path(qwen3Asr.tokenizer)
    fireRedAsrCtc.model = path(fireRedAsrCtc.model)
    canary.encoder = path(canary.encoder)
    canary.decoder = path(canary.decoder)
    cohereTranscribe.encoder = path(cohereTranscribe.encoder)
    cohereTranscribe.decoder = path(cohereTranscribe.decoder)
    teleSpeech = path(teleSpeech)
    tokens = path(tokens)
    bpeVocab = path(bpeVocab)
}
