package works.resolve.scribe

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import works.resolve.scribe.ime.AudioLevels

/**
 * One loaded Sherpa recognizer and at most one microphone session. The caller's
 * serialized worker owns load/start/stop/close. During a session the decoder
 * thread alone calls Sherpa, and stop joins it before any model-level call.
 * Events carry the session ID and are delivered on the main thread.
 */
internal class DictationEngine(
    private val context: Context,
    private val onReady: (Long) -> Unit,
    private val onPartial: (Long, String) -> Unit,
    private val onFinal: (Long, String) -> Unit,
    private val onError: (Long) -> Unit,
    private val onLevel: (Long, Float) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var loadedModel: SpeechModel? = null
    private var recognizer: OnlineRecognizer? = null
    private var session: Session? = null

    fun load(model: SpeechModel) {
        check(session == null)
        if (loadedModel == model) return

        releaseRecognizer()
        val directory = SpeechModels.directory(context, model)
        fun path(file: String) = File(directory, file).absolutePath

        recognizer = OnlineRecognizer(
            config = OnlineRecognizerConfig(
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = path(model.encoder),
                        decoder = path(model.decoder),
                        joiner = path(model.joiner)
                    ),
                    tokens = path(model.tokens),
                    modelType = model.modelType
                )
            )
        )
        loadedModel = model
    }

    fun start(id: Long) {
        check(session == null)
        val started = Session(id, checkNotNull(recognizer))
        started.decoder = Thread({ decode(started) }, "scribe-sherpa-decode")
        started.capture = Thread({ capture(started) }, "scribe-mic-capture")
        session = started
        started.decoder.start()
        started.capture.start()
    }

    fun stop(keepTrailingText: Boolean) {
        val stopping = session ?: return
        if (!keepTrailingText) stopping.drain = false
        stopping.record = false
        stopping.capture.join()
        stopping.decoder.join()
        session = null
    }

    fun close() {
        stop(keepTrailingText = false)
        releaseRecognizer()
    }

    private fun releaseRecognizer() {
        val releasing = recognizer
        recognizer = null
        loadedModel = null
        releasing?.release()
    }

    private fun fail(session: Session) {
        session.drain = false
        session.record = false
        main.post { onError(session.id) }
    }

    // The service checks permission before starting; revocation routes to onError.
    @SuppressLint("MissingPermission")
    private fun capture(session: Session) {
        var recorder: AudioRecord? = null
        try {
            if (!session.record) return
            val minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL,
                ENCODING,
                maxOf(minBytes, MIN_BUFFER_BYTES)
            )
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            if (!session.record) return
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            main.post { onReady(session.id) }

            val samples = ShortArray(READ_SAMPLES)
            while (session.record) {
                val read = recorder.read(samples, 0, samples.size)
                check(read > 0) { "Microphone read failed" }
                // Bound lag instead of keeping an ever-growing audio backlog.
                // This producer reserves the last slot for the end marker.
                check(session.audio.remainingCapacity() > 1) { "Recognition fell behind" }
                session.audio.add(FloatArray(read) { samples[it] / 32768f })
                val chunk = if (read == samples.size) samples else samples.copyOf(read)
                val level = AudioLevels.magnitudeOf(AudioLevels.rms(chunk))
                main.post { onLevel(session.id, level) }
            }
        } catch (_: Exception) {
            if (session.record) fail(session)
        } finally {
            try {
                recorder?.release()
            } finally {
                session.audio.add(END_OF_STREAM)
            }
        }
    }

    private fun decode(session: Session) {
        val recognizer = session.recognizer
        try {
            recognizer.createStream().use { stream ->
                var lastPartial = ""
                var audioSinceReset = false
                while (session.drain) {
                    val audio = session.audio.take()
                    if (!session.drain || audio === END_OF_STREAM) break
                    stream.acceptWaveform(audio, SAMPLE_RATE)
                    audioSinceReset = true
                    if (!recognizer.isReady(stream)) continue

                    decodeReady(recognizer, stream)
                    val text = recognizer.getResult(stream).text.trim()
                    if (recognizer.isEndpoint(stream)) {
                        if (text.isNotEmpty() || lastPartial.isNotEmpty()) {
                            main.post { onFinal(session.id, text) }
                        }
                        recognizer.reset(stream)
                        lastPartial = ""
                        audioSinceReset = false
                    } else if (text != lastPartial) {
                        main.post { onPartial(session.id, text) }
                        lastPartial = text
                    }
                }
                if (session.drain && audioSinceReset) {
                    // inputFinished alone doesn't supply the last encoder chunk's right context.
                    stream.acceptWaveform(FloatArray(TAIL_SAMPLES), SAMPLE_RATE)
                    stream.inputFinished()
                    decodeReady(recognizer, stream)
                    val text = recognizer.getResult(stream).text.trim()
                    if (text.isNotEmpty() || lastPartial.isNotEmpty()) {
                        main.post { onFinal(session.id, text) }
                    }
                }
            }
        } catch (_: Exception) {
            if (session.drain) fail(session)
        }
    }

    private fun decodeReady(recognizer: OnlineRecognizer, stream: OnlineStream) {
        while (recognizer.isReady(stream)) recognizer.decode(stream)
    }

    private class Session(val id: Long, val recognizer: OnlineRecognizer) {
        @Volatile var record = true
        @Volatile var drain = true
        val audio = LinkedBlockingQueue<FloatArray>(QUEUE_CHUNKS + 1)
        lateinit var capture: Thread
        lateinit var decoder: Thread
    }

    private companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val READ_SAMPLES = 512 // ~32 ms at 16 kHz
        const val MIN_BUFFER_BYTES = 2048
        const val QUEUE_CHUNKS = 96 // ~3 s of input, plus the end marker
        const val TAIL_SAMPLES = SAMPLE_RATE * 12 / 10 // 1.2 s of synthetic silence
        val END_OF_STREAM = FloatArray(0)
    }
}
