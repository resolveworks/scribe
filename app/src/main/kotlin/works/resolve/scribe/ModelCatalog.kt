package works.resolve.scribe

import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig

/** Scribe's download catalogue. IDs are the official Sherpa archive stems. */
internal object ModelCatalog {
    private const val MANDARIN = "cmn"

    // NVIDIA's transcription-ready locales, not the broader supported/fine-tuning lists.
    private val nemotronLocales = listOf(
        "en-US", "en-GB", "es-US", "es-ES", "fr-FR", "fr-CA", "it-IT", "pt-BR", "pt-PT",
        "nl-NL", "de-DE", "tr-TR", "ru-RU", "ar-AR", "hi-IN", "ja-JP", "ko-KR", "vi-VN", "uk-UA"
    )

    val models: List<SpeechModel> by lazy {
        buildList {
            // Preset numbers refer to the Android AAR pinned in libs.versions.toml.
            listOf(80, 160, 560, 1120).forEachIndexed { index, chunk ->
                add(preset(30 + index, "Nemotron English 0.6B · $chunk ms · INT8", "en"))
            }
            add(preset(10, "Zipformer English · 20M", "en"))
            add(preset(6, "Zipformer English · Large", "en"))

            // Sherpa's streaming Flutter demo autodetects the NeMo family from ONNX metadata.
            for (chunk in listOf(80, 160, 320, 560, 1120)) {
                val id = "sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-${chunk}ms-int8-2026-06-11"
                add(
                    transducer(
                        id = id,
                        name = "Nemotron 3.5 0.6B · $chunk ms · INT8",
                        languages = nemotronLocales,
                        encoder = "encoder.int8.onnx",
                        decoder = "decoder.int8.onnx",
                        joiner = "joiner.int8.onnx"
                    )
                )
            }

            add(preset(15, "Mandarin Zipformer CTC · Small · INT8", MANDARIN))
            add(preset(16, "Mandarin Zipformer CTC · Small · FP32", MANDARIN))
            add(preset(17, "Mandarin Zipformer CTC · Regular · INT8", MANDARIN))
            add(preset(19, "Mandarin Zipformer CTC · Regular · FP16", MANDARIN))
            add(preset(18, "Mandarin Zipformer CTC · Regular · FP32", MANDARIN))
            add(mandarinXl("int8"))
            add(mandarinXl("fp16"))

            // The upstream X-ASR demo and export workflow keep the FP32 decoder even in INT8.
            for (chunk in listOf(160, 480, 960, 1920)) {
                for (int8 in listOf(true, false)) {
                    val archiveSuffix = if (int8) "-int8" else ""
                    val graphSuffix = if (int8) ".int8" else ""
                    val precision = if (int8) "INT8" else "FP32"
                    val id =
                        "sherpa-onnx-x-asr-${chunk}ms-streaming-zipformer-transducer-zh-en-punct" +
                            "$archiveSuffix-2026-06-05"
                    add(
                        transducer(
                            id = id,
                            name = "X-ASR Streaming · $chunk ms · $precision",
                            languages = listOf(MANDARIN, "en"),
                            encoder = "encoder$graphSuffix.onnx",
                            decoder = "decoder.onnx",
                            joiner = "joiner$graphSuffix.onnx",
                            modelType = "zipformer2"
                        )
                    )
                }
            }

            add(preset(21, "Kroko Zipformer · English", "en"))
            add(preset(22, "Kroko Zipformer · Spanish", "es"))
            add(preset(23, "Kroko Zipformer · French", "fr"))
            add(preset(24, "Kroko Zipformer · German", "de"))

            add(preset(25, "Vosk Zipformer · Russian Small · INT8", "ru"))
            add(preset(26, "Vosk Zipformer · Russian Small · FP32", "ru"))
            add(preset(29, "Vosk Zipformer · Bengali", "bn"))

            // These are the files from Sherpa's export-peng-cheng-starling workflow.
            val checkpoint = "epoch-75-avg-11-chunk-16-left-128"
            add(
                transducer(
                    id = "sherpa-onnx-streaming-zipformer-ar_en_id_ja_ru_th_vi_zh-2025-02-10",
                    name = "PengChengStarling",
                    languages = listOf("id", "th"),
                    encoder = "encoder-$checkpoint.int8.onnx",
                    decoder = "decoder-$checkpoint.onnx",
                    joiner = "joiner-$checkpoint.int8.onnx",
                    modelType = "zipformer2"
                )
            )
        }
    }

    private val byId by lazy { models.associateBy { it.id } }

    // Existing downloads and selections survive a catalogue change. They cannot be downloaded
    // again from this list, and we don't guess language tags for them based on the archive name.
    val legacyModels: List<SpeechModel> by lazy {
        SherpaPresets.legacyModels.filterNot { it.id in byId }
    }
    private val legacyById by lazy { legacyModels.associateBy { it.id } }

    fun find(id: String): SpeechModel? = byId[id] ?: legacyById[id]

    private fun preset(index: Int, name: String, vararg languages: String): SpeechModel =
        SherpaPresets.streamingModel(index).copy(name = name, languageTags = languages.toList())

    private fun mandarinXl(precision: String): SpeechModel {
        val id = "sherpa-onnx-streaming-zipformer-ctc-zh-xlarge-$precision-2025-06-30"
        return SherpaPresets.streamingModel {
            OnlineModelConfig(
                zipformer2Ctc = OnlineZipformer2CtcModelConfig(model = "$id/model.$precision.onnx"),
                tokens = "$id/tokens.txt",
                modelType = "zipformer2"
            )
        }.copy(
            name = "Mandarin Zipformer CTC · XL · ${precision.uppercase()}",
            languageTags = listOf(MANDARIN)
        )
    }

    private fun transducer(
        id: String,
        name: String,
        languages: List<String>,
        encoder: String,
        decoder: String,
        joiner: String,
        modelType: String = ""
    ): SpeechModel = SherpaPresets.streamingModel {
        OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = "$id/$encoder",
                decoder = "$id/$decoder",
                joiner = "$id/$joiner"
            ),
            tokens = "$id/tokens.txt",
            modelType = modelType
        )
    }.copy(name = name, languageTags = languages)
}
