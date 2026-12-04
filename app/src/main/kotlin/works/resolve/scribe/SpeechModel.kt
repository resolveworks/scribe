package works.resolve.scribe

import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import java.io.File

/** An upstream preset and the files it expects in the installed model directory. */
internal data class SpeechModel(
    val id: String,
    val files: List<String>,
    val streaming: Boolean,
    val config: (File) -> SherpaConfig
)

internal sealed interface SherpaConfig {
    data class Online(val value: OnlineRecognizerConfig) : SherpaConfig

    data class Offline(val value: OfflineRecognizerConfig) : SherpaConfig
}
