package works.resolve.scribe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import works.resolve.scribe.ime.DictationEdits
import works.resolve.scribe.ime.EditorActions
import works.resolve.scribe.ime.TextJoining
import works.resolve.scribe.ui.ime.DictationState
import works.resolve.scribe.ui.ime.ImeKeyboard
import works.resolve.scribe.ui.theme.ScribeTheme

/**
 * Starts a Sherpa session while the input view is shown. Each session belongs
 * to one editor; results from a stopped session can't spill into the next one.
 */
class ScribeInputMethodService :
    InputMethodService(),
    LifecycleOwner,
    SavedStateRegistryOwner {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var worker: ExecutorService

    private lateinit var engine: DictationEngine
    private var destroyed = false
    private var inputViewActive = false

    private class EditorSession(val id: Long, val connection: InputConnection) {
        // Editing state is only accessed on the main thread.
        val edits = DictationEdits()
        var pendingSeparator: String? = null
    }

    /** The worker checks this before starting capture after a blocking model load. */
    @Volatile private var activeSession: EditorSession? = null

    /** A hidden keyboard may flush into the same editor until the next input/view starts. */
    private var finishingSession: EditorSession? = null
    private var nextSessionId = 0L

    private var dictationState by mutableStateOf(DictationState.IDLE)

    /** Live mic loudness 0..1; main-thread only, rendered by the input view. */
    private var micLevel by mutableStateOf(0f)

    /** If setup didn't fix the prerequisites, return to the previous keyboard next time. */
    private var setupPromptShown = false

    // ComposeView needs owners when it is hosted outside an Activity or
    // Fragment. Their lifetime follows the service/window callbacks.
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    private var inputComposeView: ComposeView? = null

    // -- Lifecycle -----------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        worker = Executors.newSingleThreadExecutor()
        engine = DictationEngine(
            context = this,
            onReady = ::onEngineReady,
            onPartial = ::onPartialText,
            onFinal = ::onFinalLine,
            onError = ::onEngineError,
            onLevel = ::onMicLevel
        )
    }

    override fun onDestroy() {
        destroyed = true
        stopDictation(keepTrailingText = false)
        worker.execute { engine.close() }
        worker.shutdown()
        inputComposeView?.disposeComposition()
        inputComposeView = null
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        inputComposeView?.disposeComposition()
        // A window Recomposer looks up its owners from the IME window's root,
        // not only from the returned input view, so install them on both.
        window?.window?.decorView?.apply {
            setViewTreeLifecycleOwner(this@ScribeInputMethodService)
            setViewTreeSavedStateRegistryOwner(this@ScribeInputMethodService)
        }
        // The keyboard is open exactly while dictation is wanted, so keep
        // the screen awake for the life of its window: the flag is inert the
        // moment the IME dialog hides, no state tracking needed.
        window?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@ScribeInputMethodService)
            setViewTreeSavedStateRegistryOwner(this@ScribeInputMethodService)
            setContent {
                ScribeTheme {
                    ImeKeyboard(
                        state = dictationState,
                        level = micLevel,
                        onBack = ::switchToPreviousInputMethod,
                        onDelete = ::deleteBackwards,
                        onMicClick = ::onMicClicked,
                        onEnter = ::performEnter
                    )
                }
            }
            inputComposeView = this
        }
    }

    // Never take over the whole screen, in either orientation.
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        stopDictation(keepTrailingText = false)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        inputViewActive = true
        startDictation()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        inputViewActive = false
        // Don't call the default finishComposingText here: Sherpa may replace
        // the partial with a true final, and otherwise we discard it.
        stopDictation(keepTrailingText = !finishingInput)
    }

    override fun onFinishInput() {
        inputViewActive = false
        stopDictation(keepTrailingText = false)
        super.onFinishInput()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        inputViewActive = false
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    // -- Prerequisites --------------------------------------------------------

    /** The IME never requests microphone permission itself. */
    private fun micPermissionGranted(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * A setup-fixable prerequisite (model or microphone permission) is
     * missing. The first time, setup is pushed at the point of use; if the
     * user already saw setup and came back without fixing things, silently
     * return to their previous keyboard.
     */
    private fun handlePrerequisitesMissing() {
        if (!setupPromptShown) {
            setupPromptShown = true
            openSetupScreen()
        } else {
            switchToPreviousInputMethod()
        }
    }

    private fun openSetupScreen() {
        // Bring setup forward at the point of use, like the system permission prompt.
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    // -- Dictation -----------------------------------------------------------

    private fun onMicClicked() = startDictation(fromMic = true)

    private fun startDictation(fromMic: Boolean = false) {
        if (destroyed || !inputViewActive || activeSession != null) return
        val connection = currentInputConnection ?: return
        // A quick reopen must not let the previous session edit this field.
        clearPartial(finishingSession)
        finishingSession = null
        val session = EditorSession(++nextSessionId, connection)
        activeSession = session
        dictationState = DictationState.LOADING
        worker.execute {
            if (activeSession !== session) return@execute
            val model = SpeechModels.selectedModel(this)
            if (model == null || !micPermissionGranted()) {
                main.post {
                    if (activeSession !== session) return@post
                    activeSession = null
                    dictationState = DictationState.IDLE
                    if (fromMic) openSetupScreen() else handlePrerequisitesMissing()
                }
                return@execute
            }
            try {
                engine.load(model)
                if (activeSession === session) engine.start(session.id)
            } catch (_: Exception) {
                main.post { onEngineError(session.id) }
            } catch (_: LinkageError) {
                main.post { onEngineError(session.id) }
            }
        }
    }

    private fun stopDictation(keepTrailingText: Boolean) {
        val stopping = activeSession
        activeSession = null
        dictationState = DictationState.IDLE
        micLevel = 0f
        if (!keepTrailingText) {
            clearPartial(stopping ?: finishingSession)
            finishingSession = null
        } else if (stopping != null) {
            finishingSession = stopping
        }
        if (destroyed || stopping == null) return
        worker.execute {
            engine.stop(keepTrailingText)
            if (keepTrailingText) {
                // The decoder has posted any remaining finals before stop returns.
                main.post {
                    if (finishingSession === stopping) {
                        clearPartial(stopping)
                        finishingSession = null
                    }
                }
            }
        }
    }

    private fun onEngineReady(id: Long) {
        if (activeSession?.id != id) return
        dictationState = DictationState.LISTENING
        inputComposeView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    // -- Recognition output ---------------------------------------------------

    private fun onPartialText(id: Long, segmentId: Long, text: String) {
        val session = activeSession ?: return
        val connection = session.connection
        if (session.id != id || connection !== currentInputConnection) return
        if (!session.edits.accepts(segmentId)) return
        if (text.isEmpty()) {
            clearPartial(session)
        } else {
            val composing = connection.setComposingText(separatorForCurrentField(session) + text, 1)
            session.edits.composingSegment = if (composing) segmentId else null
        }
    }

    private fun onFinalLine(id: Long, segmentId: Long?, text: String) {
        val session = activeSession ?: finishingSession ?: return
        val connection = session.connection
        if (session.id != id || connection !== currentInputConnection) return
        if (!session.edits.accepts(segmentId)) return
        if (text.isEmpty()) {
            clearPartial(session)
        } else {
            connection.commitText(separatorForCurrentField(session) + text, 1)
            session.edits.composingSegment = null
            session.pendingSeparator = null
        }
    }

    private fun clearPartial(session: EditorSession?) {
        if (session == null) return
        if (session.edits.composingSegment != null &&
            session.connection === currentInputConnection
        ) {
            session.connection.commitText("", 1)
        }
        session.edits.composingSegment = null
        session.pendingSeparator = null
    }

    private fun separatorForCurrentField(session: EditorSession): String = session.pendingSeparator
        ?: TextJoining.leadingSeparator(session.connection.getTextBeforeCursor(1, 0))
            .also { session.pendingSeparator = it }

    private fun onMicLevel(id: Long, level: Float) {
        if (activeSession?.id == id && dictationState == DictationState.LISTENING) {
            micLevel = level
        }
    }

    private fun onEngineError(id: Long) {
        if (activeSession?.id != id) return
        stopDictation(keepTrailingText = false)
        dictationState = DictationState.FAILED
    }

    // -- Editing keys --------------------------------------------------------

    private fun deleteBackwards() {
        val connection = currentInputConnection ?: return
        val session = (activeSession ?: finishingSession)?.takeIf { it.connection === connection }
        when {
            session?.edits?.cancelComposingSegment() == true -> clearPartial(session)
            !connection.getSelectedText(0).isNullOrEmpty() -> connection.commitText("", 1)
            else -> connection.deleteSurroundingTextInCodePoints(1, 0)
        }
    }

    private fun performEnter() {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val decision = EditorActions.decide(
            info?.actionId ?: 0,
            info?.actionLabel,
            info?.imeOptions ?: 0
        )
        when (decision) {
            is EditorActions.Decision.Perform -> ic.performEditorAction(decision.actionId)

            EditorActions.Decision.SendEnterKey -> {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            }
        }
    }
}
