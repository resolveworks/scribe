package works.resolve.scribe

import android.content.Intent
import android.database.ContentObserver
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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
    private val engine = DictationEngine
    private var destroyed = false
    private var inputViewActive = false

    // Keep an explicit pause across editor restarts until the keyboard is hidden.
    private var micPaused = false

    private inner class EditorSession(val connection: InputConnection, fromMic: Boolean) {
        // Editing state is only accessed on the main thread.
        val edits = DictationEdits()
        var pendingSeparator: String? = null
        val levelListener: (Float) -> Unit = { level -> onMicLevel(this, level) }
        val request = DictationEngine.Request(
            onReady = { onEngineReady(this) },
            onPartial = { segment, text -> onPartialText(this, segment, text) },
            onFinal = { segment, text -> onFinalLine(this, segment, text) },
            onError = { failure -> onEngineError(this, failure, fromMic) },
            onLevel = levelListener.takeIf { micLevel != null }
        )
    }

    /** The worker checks this before starting capture after a blocking model load. */
    @Volatile private var activeSession: EditorSession? = null

    /** A paused or hidden keyboard may flush into the same editor until the next session. */
    private var finishingSession: EditorSession? = null

    private var dictationState by mutableStateOf(DictationState.IDLE)

    /** Live mic loudness 0..1, or null when system animations are off. Main-thread only. */
    private var micLevel by mutableStateOf<Float?>(null)

    private val animatorScaleObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = updateMicActivity()
    }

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
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            animatorScaleObserver
        )
        updateMicActivity()
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onDestroy() {
        destroyed = true
        contentResolver.unregisterContentObserver(animatorScaleObserver)
        stopDictation(keepTrailingText = false)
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
        // Keep the screen awake while the keyboard is open so it won't time
        // out during dictation. The flag is inert when the IME dialog hides.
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
        if (!micPaused) startDictation()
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
        micPaused = false
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    // -- Prerequisites --------------------------------------------------------

    /**
     * A setup-fixable prerequisite (model or microphone permission) is
     * missing. The first time, setup is pushed at the point of use; if the
     * user already saw setup and came back without fixing things, silently
     * return to their previous keyboard.
     */
    private fun handlePrerequisitesMissing(fromMic: Boolean) {
        if (fromMic) {
            openSetupScreen()
        } else if (!setupPromptShown) {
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

    private fun onMicClicked() {
        if (destroyed || !inputViewActive) return
        micPaused = activeSession != null
        if (micPaused) {
            stopDictation(keepTrailingText = true)
        } else {
            startDictation(fromMic = true)
        }
    }

    private fun startDictation(fromMic: Boolean = false) {
        if (destroyed || !inputViewActive || activeSession != null) return
        val connection = currentInputConnection ?: return
        // A quick resume or reopen must not let the previous session edit this field.
        clearFinishingSession()
        if (!hasMicPermission()) {
            handlePrerequisitesMissing(fromMic)
            return
        }
        val session = EditorSession(connection, fromMic)
        activeSession = session
        dictationState = DictationState.LOADING
        engine.worker.execute {
            engine.start(applicationContext, session.request) { activeSession === session }
        }
    }

    private fun stopDictation(keepTrailingText: Boolean) {
        val stopping = activeSession
        activeSession = null
        dictationState = DictationState.IDLE
        if (micLevel != null) micLevel = 0f
        if (!keepTrailingText) {
            clearPartial(stopping)
            clearFinishingSession()
        } else if (stopping != null) {
            finishingSession = stopping
        }
        if (stopping == null) return
        // The shared worker must finish this session even if the IME is being destroyed.
        engine.worker.execute {
            engine.stop(stopping.request, keepTrailingText)
            if (keepTrailingText) {
                // The decoder has posted any remaining finals before stop returns.
                main.post { clearFinishingSession(stopping) }
            }
        }
    }

    private fun clearFinishingSession(session: EditorSession? = finishingSession) {
        if (finishingSession !== session) return
        finishingSession = null
        clearPartial(session)
    }

    private fun onEngineReady(session: EditorSession) {
        if (activeSession !== session) return
        dictationState = DictationState.LISTENING
        inputComposeView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    // -- Recognition output ---------------------------------------------------

    private fun onPartialText(session: EditorSession, segmentId: Long, text: String) {
        val connection = session.connection
        if (activeSession !== session || connection !== currentInputConnection) return
        if (!session.edits.accepts(segmentId)) return
        if (text.isEmpty()) {
            clearPartial(session)
        } else {
            val composing = connection.setComposingText(separatorForCurrentField(session) + text, 1)
            session.edits.composingSegment = if (composing) segmentId else null
        }
    }

    private fun onFinalLine(session: EditorSession, segmentId: Long, text: String) {
        if ((activeSession ?: finishingSession) !== session) return
        val connection = session.connection
        if (connection !== currentInputConnection || !session.edits.accepts(segmentId)) return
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

    private fun updateMicActivity() {
        // Android's Remove animations setting zeros this scale. The halo is drawn from audio
        // levels, not a Compose animation, so we have to opt out of those updates ourselves.
        val enabled = Settings.Global.getFloat(
            contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) > 0f
        if (enabled == (micLevel != null)) return
        micLevel = if (enabled) 0f else null
        activeSession?.let { it.request.onLevel = if (enabled) it.levelListener else null }
    }

    private fun onMicLevel(session: EditorSession, level: Float) {
        // A callback can already be queued when the halo is turned off.
        if (micLevel == null || activeSession !== session) return
        micLevel = level
    }

    private fun onEngineError(
        session: EditorSession,
        failure: DictationEngine.Failure,
        fromMic: Boolean
    ) {
        if (activeSession !== session) return
        stopDictation(keepTrailingText = false)
        if (failure == DictationEngine.Failure.NO_MODEL) {
            handlePrerequisitesMissing(fromMic)
        } else {
            dictationState = DictationState.FAILED
        }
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
