package works.resolve.scribe

import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import java.io.File

/** A Sherpa archive and the configuration for its installed files. */
internal data class SpeechModel(
    val id: String,
    val files: List<String>,
    val name: String = id.removePrefix("sherpa-onnx-"),
    val languageTags: List<String> = emptyList(),
    val config: (File) -> OnlineRecognizerConfig
) {
    val languages: Set<String> = languageTags.map { it.substringBefore('-') }.toSet()
}
