package works.resolve.scribe

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.HexFormat
import javax.net.ssl.HttpsURLConnection
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarConstants.LF_NORMAL
import org.apache.commons.compress.archivers.tar.TarConstants.LF_OLDNORM
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

internal enum class ModelInstallPhase { DOWNLOAD, UNPACK }

internal data class ModelInstallProgress(val phase: ModelInstallPhase, val percent: Int)

/** Blocking store. Setup serializes all writes; the IME can read concurrently. */
internal object SpeechModels {
    private fun root(context: Context): File = File(context.noBackupFilesDir, "speech-models")

    fun directory(context: Context, model: SpeechModel): File = File(root(context), model.id)

    fun vadFile(context: Context): File = File(root(context), GeneratedSherpaCatalog.vad.name)

    /** Returns the explicit selection only if the model and its dependencies are installed. */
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
        return GeneratedSherpaCatalog.models.firstOrNull { it.id == id && isInstalled(context, it) }
    }

    fun isInstalled(context: Context, model: SpeechModel): Boolean =
        hasModelFiles(directory(context, model), model) &&
            (model.streaming || hasAsset(vadFile(context), GeneratedSherpaCatalog.vad))

    // Hashes are checked at install; the IME only needs this cheap completeness check.
    private fun hasModelFiles(directory: File, model: SpeechModel): Boolean =
        directory.isDirectory && model.files.all { path ->
            val file = File(directory, path)
            file.isFile || (file.isDirectory && file.list()?.isNotEmpty() == true)
        } && model.extras.all { hasAsset(File(directory, it.name), it) }

    private fun hasAsset(file: File, asset: SherpaAsset): Boolean =
        file.isFile && file.length() == asset.sizeBytes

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

    fun install(context: Context, model: SpeechModel, onProgress: (ModelInstallProgress) -> Unit) {
        if (isInstalled(context, model)) return

        val staging = File(root(context), ".staging")
        val payload = File(staging, "model")
        // A killed process may leave this directory behind. Start fresh on retry.
        if (!staging.deleteRecursively() || !payload.mkdirs()) {
            throw IOException("Cannot create model staging directory")
        }
        try {
            val archive = SherpaAsset("${model.id}.tar.bz2", model.sizeBytes, model.sha256)
            val vad = GeneratedSherpaCatalog.vad
            val vadDestination = vadFile(context)
            val needsVad = !model.streaming && !hasAsset(vadDestination, vad)
            val total = archive.sizeBytes + model.extras.sumOf { it.sizeBytes } +
                (if (needsVad) vad.sizeBytes else 0L)
            var lastProgress: ModelInstallProgress? = null
            fun report(phase: ModelInstallPhase, percent: Int) {
                if (lastProgress?.phase == phase && lastProgress?.percent == percent) return
                val progress = ModelInstallProgress(phase, percent)
                lastProgress = progress
                onProgress(progress)
            }

            var completed = 0L
            fun download(asset: SherpaAsset, destination: File) {
                downloadAsset(asset, destination) { bytes ->
                    val percent = (100 * (completed + bytes) / total).toInt()
                    report(ModelInstallPhase.DOWNLOAD, percent.coerceAtMost(99))
                }
                completed += asset.sizeBytes
            }

            val archiveFile = File(staging, "archive.tar.bz2")
            download(archive, archiveFile)
            for (extra in model.extras) download(extra, File(payload, extra.name))
            val stagedVad = File(staging, "vad.onnx")
            if (needsVad) download(vad, stagedVad)

            // Work here is local: unpack the already verified archive, then publish.
            report(ModelInstallPhase.UNPACK, 0)
            extractModel(archiveFile, payload, model) { compressedBytes ->
                val percent = (100 * compressedBytes / archive.sizeBytes).toInt()
                report(ModelInstallPhase.UNPACK, percent.coerceAtMost(99))
            }
            if (!hasModelFiles(payload, model)) throw IOException("Incomplete model archive")
            report(ModelInstallPhase.UNPACK, 100)

            if (needsVad) Files.move(stagedVad.toPath(), vadDestination.toPath(), ATOMIC_MOVE)
            val destination = directory(context, model)
            if (!destination.deleteRecursively()) {
                throw IOException("Cannot replace incomplete model")
            }
            // Publish all required model files together, after the shared dependency exists.
            Files.move(payload.toPath(), destination.toPath(), ATOMIC_MOVE)
        } finally {
            staging.deleteRecursively()
        }
    }

    internal fun extractModel(
        archive: File,
        payload: File,
        model: SpeechModel,
        onCompressedBytes: (Long) -> Unit
    ) {
        val requiredPaths = model.files.map { it.trimEnd('/') }
        archive.inputStream().buffered().use { input ->
            // Measure decoder consumption, not disk read-ahead. Report on reads below the tar
            // parser so progress advances even while it discards entries we don't keep.
            val decoder = object : BZip2CompressorInputStream(input) {
                override fun read(): Int = super.read().also { onCompressedBytes(compressedCount) }

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                    super.read(bytes, offset, length).also { onCompressedBytes(compressedCount) }
            }
            decoder.use { bzip2 ->
                TarArchiveInputStream(bzip2).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        if (!entry.isCheckSumOK) throw IOException("Invalid tar header")
                        // Only regular files; do not materialize links, devices or tar metadata.
                        val regular = entry.linkFlag == LF_NORMAL || entry.linkFlag == LF_OLDNORM
                        if (!regular || entry.isSparse) continue
                        val path = relativePath(entry.name, model.id) ?: continue
                        if (requiredPaths.none { path == it || path.startsWith("$it/") }) continue

                        // Create parents in the private staging area, never from tar links.
                        val outputFile = File(payload, path)
                        Files.createDirectories(outputFile.parentFile!!.toPath())
                        writeNewFile(outputFile) { output ->
                            if (tar.copyTo(output, 64 * 1024) != entry.size) {
                                throw IOException("Truncated archive file: $path")
                            }
                        }
                    }
                    // Finish the bzip2 stream so its checksum is checked past the tar end marker.
                    bzip2.transferTo(OutputStream.nullOutputStream())
                }
            }
        }
    }

    private fun relativePath(name: String, modelId: String): String? {
        // GNU tar can prefix paths with ./; all remaining components must be literal names.
        val components = name.removePrefix("./").split('/')
        if (components.size < 2 || components.first() != modelId) return null
        val unsafe = components.any { segment ->
            segment.isEmpty() || segment == "." || segment == ".." ||
                '\\' in segment || '\u0000' in segment
        }
        if (unsafe) throw IOException("Unsafe model archive path")
        return components.drop(1).joinToString("/")
    }

    private fun downloadAsset(asset: SherpaAsset, destination: File, onBytes: (Long) -> Unit) {
        val url = URI(
            "https",
            "github.com",
            "/k2-fsa/sherpa-onnx/releases/download/asr-models/${asset.name}",
            null
        ).toURL()
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Model file request failed: HTTP ${connection.responseCode}")
            }

            val digest = asset.sha256?.let { MessageDigest.getInstance("SHA-256") }
            connection.inputStream.use { input ->
                writeNewFile(destination) { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (written > asset.sizeBytes) {
                            throw IOException("Oversize model file: ${asset.name}")
                        }
                        output.write(buffer, 0, count)
                        digest?.update(buffer, 0, count)
                        onBytes(written)
                    }
                    if (written != asset.sizeBytes) {
                        throw IOException("Truncated model file: ${asset.name}")
                    }
                    if (digest != null) {
                        val sha256 = HexFormat.of().formatHex(digest.digest())
                        if (!sha256.equals(asset.sha256, ignoreCase = true)) {
                            throw IOException("Model checksum mismatch: ${asset.name}")
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private inline fun writeNewFile(destination: File, write: (FileOutputStream) -> Unit) {
        if (!destination.createNewFile()) {
            throw IOException("Duplicate model file: ${destination.name}")
        }
        FileOutputStream(destination).use { output ->
            write(output)
            output.fd.sync()
        }
    }
}
