package works.resolve.scribe

import android.content.Context
import androidx.annotation.StringRes
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.HexFormat
import javax.net.ssl.HttpsURLConnection

internal data class ModelFile(val name: String, val size: Long, val sha256: String? = null)

internal enum class SpeechModel(
    val id: String,
    @get:StringRes val nameRes: Int,
    val repo: String,
    val revision: String,
    val modelType: String,
    encoderFile: ModelFile,
    decoderFile: ModelFile,
    joinerFile: ModelFile
) {
    // Sherpa ONNX v2.0.3 Android presets 10 and 6. Sizes and LFS SHA-256s are from
    // https://huggingface.co/api/models/csukuangfj/<repo>/tree/<revision>.
    ZIPFORMER_20M(
        id = "zipformer-20m",
        nameRes = R.string.setup_model_zipformer_20m,
        repo = "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17",
        revision = "d42f2d9f7ca24806fb667456a18a9f1b60f70d16",
        modelType = "zipformer",
        encoderFile = ModelFile(
            "encoder-epoch-99-avg-1.int8.onnx",
            42_845_182,
            "3810755ce7c3ab26b42a8bcf39d191308fa27fb0f53358823ba46141d03b7eb3"
        ),
        decoderFile = ModelFile(
            "decoder-epoch-99-avg-1.onnx",
            2_092_272,
            "45a7f940ecfb53d89fa270ad11b88b961e53a317203eb24b1c8e95ed208b0f30"
        ),
        joinerFile = ModelFile(
            "joiner-epoch-99-avg-1.int8.onnx",
            259_572,
            "e085d73b593cf9b0707f370dbd656d58327d3fe36d80d849202ef81df02cb01e"
        )
    ),
    ZIPFORMER2(
        id = "zipformer2",
        nameRes = R.string.setup_model_zipformer2,
        repo = "sherpa-onnx-streaming-zipformer-en-2023-06-26",
        revision = "672fbf1b30579d6585301139bb363f42a0ad4a24",
        modelType = "zipformer2",
        encoderFile = ModelFile(
            "encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx",
            71_083_163,
            "563fde436d16cf7607cf408cd6b30909819d03162652ef389c2450ced3f45ac1"
        ),
        decoderFile = ModelFile(
            "decoder-epoch-99-avg-1-chunk-16-left-128.onnx",
            2_092_621,
            "7bf787f90b194b307e5a4ad6a34fadb4e748304c35f78a8d66358a05b13ee6ef"
        ),
        joinerFile = ModelFile(
            "joiner-epoch-99-avg-1-chunk-16-left-128.onnx",
            1_026_405,
            "210591f72b3c56b8364f85f345dca240bc2b4c00632848f4aa923630d5639d3b"
        )
    );

    val encoder: String = encoderFile.name
    val decoder: String = decoderFile.name
    val joiner: String = joinerFile.name
    val tokens: String = "tokens.txt"

    // tokens.txt is a regular Git blob (not LFS) in both pinned revisions.
    val files = listOf(encoderFile, decoderFile, joinerFile, ModelFile(tokens, 5_048))
    val sizeBytes: Long = files.sumOf { it.size }
    val sizeMb: Int = ((sizeBytes + 500_000) / 1_000_000).toInt()
}

/** Blocking store. Setup serializes all writes; the IME can read concurrently. */
internal object SpeechModels {
    private fun root(context: Context): File = File(context.noBackupFilesDir, "speech-models")

    fun directory(context: Context, model: SpeechModel): File =
        File(root(context), "${model.id}-${model.revision}")

    /** Returns the explicit selection only if all of its published files are installed. */
    fun selectedModel(context: Context): SpeechModel? = try {
        readSelection(context)
    } catch (_: IOException) {
        null
    }

    private fun readSelection(context: Context): SpeechModel? {
        val id = try {
            Files.newBufferedReader(File(root(context), "selected").toPath()).use { it.readLine() }
        } catch (_: NoSuchFileException) {
            return null
        }
        return SpeechModel.entries.firstOrNull { it.id == id && isInstalled(context, it) }
    }

    fun isInstalled(context: Context, model: SpeechModel): Boolean {
        val directory = directory(context, model)
        // Hashes are checked at install; the IME only needs this cheap completeness check.
        return model.files.all { spec ->
            val file = File(directory, spec.name)
            file.isFile && file.length() == spec.size
        }
    }

    fun select(context: Context, model: SpeechModel, onlyIfNoneActive: Boolean = false) {
        if (onlyIfNoneActive && readSelection(context) != null) return
        if (!isInstalled(context, model)) throw IOException("Model is not installed")

        val root = root(context)
        val temp = File(root, ".selected.tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(model.id.encodeToByteArray())
                output.fd.sync()
            }
            // Same filesystem: readers see either the old or the new selection.
            Files.move(temp.toPath(), File(root, "selected").toPath(), ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    fun install(context: Context, model: SpeechModel, onProgress: (Int) -> Unit) {
        if (isInstalled(context, model)) return

        val staging = File(root(context), ".staging")
        // A killed process may leave this directory behind. Start fresh on retry.
        if (!staging.deleteRecursively() || !staging.mkdirs()) {
            throw IOException("Cannot create model staging directory")
        }
        try {
            var completed = 0L
            for (spec in model.files) {
                downloadFile(model, spec, File(staging, spec.name)) { bytes ->
                    // Leave the final percent for checksum verification, sync and publication.
                    val percent = (100 * (completed + bytes) / model.sizeBytes).toInt()
                    onProgress(percent.coerceAtMost(99))
                }
                completed += spec.size
            }

            val destination = directory(context, model)
            if (!destination.deleteRecursively()) {
                throw IOException("Cannot replace incomplete model")
            }
            // Publish all verified files at once, never a partial install.
            Files.move(staging.toPath(), destination.toPath(), ATOMIC_MOVE)
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun downloadFile(
        model: SpeechModel,
        spec: ModelFile,
        destination: File,
        onBytes: (Long) -> Unit
    ) {
        val url = URI.create(
            "https://huggingface.co/csukuangfj/${model.repo}/resolve/${model.revision}/${spec.name}"
        ).toURL()
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Model file request failed: HTTP ${connection.responseCode}")
            }

            val digest = spec.sha256?.let { MessageDigest.getInstance("SHA-256") }
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (written > spec.size) {
                            throw IOException("Oversize model file: ${spec.name}")
                        }
                        output.write(buffer, 0, count)
                        digest?.update(buffer, 0, count)
                        onBytes(written)
                    }
                    if (written != spec.size) {
                        throw IOException("Truncated model file: ${spec.name}")
                    }
                    val sha256 = digest?.let { HexFormat.of().formatHex(it.digest()) }
                    if (sha256 != spec.sha256) {
                        throw IOException("Model checksum mismatch: ${spec.name}")
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
