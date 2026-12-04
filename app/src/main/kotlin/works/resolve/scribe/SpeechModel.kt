package works.resolve.scribe

import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import java.io.File

/** A Sherpa archive and the configuration for its installed files. */
internal data class SpeechModel(
    val id: String,
    val files: List<String>,
    val streaming: Boolean,
    val name: String = id.removePrefix("sherpa-onnx-"),
    val languageTags: List<String> = emptyList(),
    val config: (File) -> SherpaConfig
) {
    val languages: Set<String> = languageTags.map { it.substringBefore('-') }.toSet()
}

internal sealed interface SherpaConfig {
    data class Online(val value: OnlineRecognizerConfig) : SherpaConfig

    data class Offline(val value: OfflineRecognizerConfig) : SherpaConfig
}
