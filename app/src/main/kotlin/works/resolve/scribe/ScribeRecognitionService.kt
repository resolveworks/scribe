package works.resolve.scribe

import android.content.ContextParams
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import works.resolve.scribe.DictationEngine.Failure

/** Adapts the shared streaming engine to one microphone utterance per Android request. */
class ScribeRecognitionService : RecognitionService() {
    private val engine = DictationEngine
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var active: Session? = null

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        // Create this before returning so Android attributes recording to the caller.
        val micContext = createContext(
            ContextParams.Builder().setNextAttributionSource(listener.callingAttributionSource)
                .build()
        )
        // Never open the mic when the client requested a different audio source.
        if (recognizerIntent.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE)) {
            return listener.error(SpeechRecognizer.ERROR_CLIENT)
        }
        if (!hasMicPermission()) {
            return listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        }

        val session = Session(
            listener,
            recognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        )
        active = session
        engine.worker.execute {
            engine.start(micContext, session.request) { session.listening }
        }
    }

    override fun onStopListening(listener: Callback) {
        active?.takeIf { it.listener === listener }?.finish(keepTrailingText = true)
    }

    override fun onCancel(listener: Callback) {
        active?.takeIf { it.listener === listener }?.cancel()
    }

    override fun onDestroy() {
        active?.cancel()
        super.onDestroy()
    }

    private inner class Session(val listener: Callback, private val partials: Boolean) {
        @Volatile private var finishing = false
        private var heardSpeech = false
        private var finalText: String? = null
        private var failure: Int? = null
        val listening: Boolean get() = active === this && !finishing

        val request = DictationEngine.Request(
            onReady = ::onReady,
            onPartial = { _, text -> onPartial(text) },
            onFinal = { _, text -> onFinal(text) },
            onError = ::onError
        )

        private fun onReady() {
            if (listening) deliver { readyForSpeech(Bundle.EMPTY) }
        }

        private fun onPartial(text: String) {
            if (!listening) return
            deliver {
                if (text.isNotEmpty()) markSpeech()
                if (partials) partialResults(resultBundle(text))
            }
        }

        private fun onFinal(text: String) {
            if (active !== this) return
            if (text.isNotEmpty() && finalText == null) finalText = text
            finish()
        }

        private fun onError(error: Failure) {
            failure = when (error) {
                Failure.BUSY -> SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                Failure.NO_MODEL -> SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                Failure.AUDIO -> SpeechRecognizer.ERROR_AUDIO
                Failure.PERMISSION -> SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                Failure.RECOGNIZER -> SpeechRecognizer.ERROR_SERVER
            }
            finish()
        }

        fun finish(keepTrailingText: Boolean = false) {
            if (!listening) return
            finishing = true
            engine.worker.execute {
                engine.stop(request, keepTrailingText)
                // The recorder is closed and any trailing finals are queued ahead of this.
                main.post {
                    if (active !== this) return@post
                    active = null
                    deliver {
                        val text = finalText
                        val failure = failure
                        when {
                            failure != null -> error(failure)

                            text != null -> {
                                markSpeech()
                                endOfSpeech()
                                results(resultBundle(text))
                            }

                            heardSpeech || keepTrailingText -> error(
                                SpeechRecognizer.ERROR_NO_MATCH
                            )

                            else -> error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        }
                    }
                }
            }
        }

        fun cancel() {
            if (active !== this) return
            active = null
            engine.worker.execute { engine.stop(request, keepTrailingText = false) }
        }

        private fun Callback.markSpeech() {
            if (heardSpeech) return
            heardSpeech = true
            beginningOfSpeech()
        }

        private inline fun deliver(block: Callback.() -> Unit) {
            try {
                listener.block()
            } catch (_: RemoteException) {
                cancel()
            }
        }
    }

    private fun resultBundle(text: String): Bundle = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }
}
