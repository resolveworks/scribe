package works.resolve.scribe

import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import java.io.File

internal data class SherpaAsset(val name: String, val sizeBytes: Long, val sha256: String?)

/** A published archive and the upstream recognizer preset for its installed files. */
internal data class SpeechModel(
    val id: String,
    val sizeBytes: Long,
    val sha256: String?,
    val files: List<String>,
    val streaming: Boolean,
    val config: (File) -> SherpaConfig,
    val languages: String? = null,
    val extras: List<SherpaAsset> = emptyList()
)

internal sealed interface SherpaConfig {
    data class Online(val value: OnlineRecognizerConfig) : SherpaConfig

    data class Offline(val value: OfflineRecognizerConfig) : SherpaConfig
}
