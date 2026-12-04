package works.resolve.scribe

import java.io.File
import java.util.Random
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechModelsTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun unpackProgressAdvancesEvenWhileSkippingAnEntry() {
        val archive = temp.newFile("model.tar.bz2")
        val payload = temp.newFolder("payload")
        val modelFile = File(payload, "encoder.onnx")
        val skippedBytes = ByteArray(512 * 1024).also { Random(0).nextBytes(it) }
        val modelBytes = byteArrayOf(1, 2, 3)
        archive.outputStream().buffered().use { output ->
            // Use 100 kB bzip2 blocks so the skipped entry spans several of them.
            TarArchiveOutputStream(BZip2CompressorOutputStream(output, 1)).use { tar ->
                tar.addFile("model/skipped.onnx", skippedBytes)
                tar.addFile("model/encoder.onnx", modelBytes)
            }
        }
        val model = SpeechModel(
            id = "model",
            sizeBytes = archive.length(),
            sha256 = null,
            files = listOf("encoder.onnx"),
            streaming = true,
            config = { error("Not needed for extraction") }
        )

        val updates = mutableListOf<Long>()
        val updatesBeforeModelFile = mutableSetOf<Long>()
        SpeechModels.extractModel(archive, payload, model) { compressedBytes ->
            updates += compressedBytes
            if (!modelFile.exists()) updatesBeforeModelFile += compressedBytes
        }

        assertTrue(updatesBeforeModelFile.count { it in 1 until archive.length() } > 1)
        assertTrue(updates.zipWithNext().all { (before, after) -> before <= after })
        assertEquals(archive.length(), updates.last())
        assertFalse(File(payload, "skipped.onnx").exists())
        assertArrayEquals(modelBytes, modelFile.readBytes())
    }

    private fun TarArchiveOutputStream.addFile(name: String, bytes: ByteArray) {
        putArchiveEntry(TarArchiveEntry(name).apply { size = bytes.size.toLong() })
        write(bytes)
        closeArchiveEntry()
    }
}
