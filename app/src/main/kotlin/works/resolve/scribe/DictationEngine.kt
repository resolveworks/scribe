package works.resolve.scribe

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineStream
import java.util.concurrent.LinkedBlockingQueue
import works.resolve.scribe.ime.AudioLevels

/**
 * One streaming Sherpa recognizer and at most one microphone session.
 * The caller's serialized worker owns load/start/stop/close. During a session
 * only the decoder calls Sherpa; stop joins it before release. Events carry the
 * session ID and are delivered on the main thread. Each segment's partials and
 * final share a segment ID.
 */
internal class DictationEngine(
    private val context: Context,
    private val onReady: (Long) -> Unit,
    private val onPartial: (Long, Long, String) -> Unit,
    private val onFinal: (Long, Long, String) -> Unit,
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
        recognizer = OnlineRecognizer(config = model.config(directory))
        loadedModel = model
    }

    fun start(id: Long) {
        check(session == null)
        val started = Session(id, checkNotNull(recognizer))
        started.decoder = Thread({ decode(started) }, "scribe-sherpa-decode")
        started.capture = Thread({ capture(started) }, "scribe-mic-capture")
        session = started
        try {
            started.decoder.start()
            started.capture.start()
        } catch (failure: Throwable) {
            // No capture thread started to send the end marker.
            started.drain = false
            started.audio.add(END_OF_STREAM)
            stop(keepTrailingText = false)
            throw failure
        }
    }

    fun stop(keepTrailingText: Boolean) {
        val stopping = session ?: return
        if (!keepTrailingText) stopping.drain = false
        stopping.record = false
        stopping.capture.join()
        stopping.decoder.join()
        stopping.audio.clear()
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

            val samples = FloatArray(READ_SAMPLES)
            while (session.record) {
                val read = recorder.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                check(read > 0) { "Microphone read failed" }
                // Bound lag instead of keeping an ever-growing audio backlog.
                // This producer reserves the last slot for the end marker.
                check(session.audio.remainingCapacity() > 1) { "Recognition fell behind" }
                val chunk = samples.copyOf(read)
                session.audio.add(chunk)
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
        try {
            decodeOnline(session, session.recognizer)
        } catch (_: Exception) {
            if (session.drain) fail(session)
        } catch (_: LinkageError) {
            if (session.drain) fail(session)
        }
    }

    private inline fun consumeAudio(session: Session, accept: (FloatArray) -> Unit) {
        while (session.drain) {
            val audio = session.audio.take()
            if (!session.drain || audio === END_OF_STREAM) break
            accept(audio)
        }
    }

    private fun decodeOnline(session: Session, recognizer: OnlineRecognizer) {
        recognizer.createStream().use { stream ->
            var lastPartial = ""
            var segmentId = 0L
            var hasAudio = false
            consumeAudio(session) { audio ->
                stream.acceptWaveform(audio, SAMPLE_RATE)
                hasAudio = true
                if (!recognizer.isReady(stream)) return@consumeAudio

                decodeReady(recognizer, stream)
                val text = recognizer.getResult(stream).text.trim()
                val currentSegment = segmentId
                if (recognizer.isEndpoint(stream)) {
                    if (text.isNotEmpty() || lastPartial.isNotEmpty()) {
                        main.post { onFinal(session.id, currentSegment, text) }
                    }
                    recognizer.reset(stream)
                    segmentId++
                    lastPartial = ""
                } else if (text != lastPartial) {
                    main.post { onPartial(session.id, currentSegment, text) }
                    lastPartial = text
                }
            }
            if (session.drain && hasAudio) {
                // Reset at an endpoint can leave unprocessed audio in the feature buffer.
                stream.acceptWaveform(FloatArray(TAIL_SAMPLES), SAMPLE_RATE)
                stream.inputFinished()
                decodeReady(recognizer, stream)
                val text = recognizer.getResult(stream).text.trim()
                if (text.isNotEmpty() || lastPartial.isNotEmpty()) {
                    val currentSegment = segmentId
                    main.post { onFinal(session.id, currentSegment, text) }
                }
            }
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
        const val ENCODING = AudioFormat.ENCODING_PCM_FLOAT
        const val READ_SAMPLES = 512 // ~32 ms at 16 kHz
        const val MIN_BUFFER_BYTES = 2 * READ_SAMPLES * Float.SIZE_BYTES
        const val QUEUE_CHUNKS = 96 // ~3 s of input

        // inputFinished flushes features, not the encoder window, whose size Kotlin can't query.
        // Pad for the catalogue's chunk intervals (up to 1.92 s) plus framing slack.
        const val TAIL_SAMPLES = SAMPLE_RATE * 5 / 2
        val END_OF_STREAM = FloatArray(0)
    }
}
