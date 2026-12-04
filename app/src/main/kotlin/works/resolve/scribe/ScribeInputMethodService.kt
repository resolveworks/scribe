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
import android.view.inputmethod.ExtractedTextRequest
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
import works.resolve.scribe.ime.Backspace
import works.resolve.scribe.ime.CommittedLine
import works.resolve.scribe.ime.EditorActions
import works.resolve.scribe.ime.TextJoining
import works.resolve.scribe.ui.ime.DictationState
import works.resolve.scribe.ui.ime.ImeKeyboard
import works.resolve.scribe.ui.theme.ScribeTheme

/** How much text before the cursor to inspect for word deletion at once. */
private const val WORD_WINDOW_CHARS = 256

/** Upper bound for the growing window, to keep the fetch bounded. */
private const val WORD_WINDOW_MAX_CHARS = 4096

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

    private class EditorSession(val id: Long, val connection: InputConnection)

    /** The worker checks this before starting capture after a blocking model load. */
    @Volatile private var activeSession: EditorSession? = null

    /** A hidden keyboard may flush into the same editor until the next input/view starts. */
    private var finishingSession: EditorSession? = null
    private var nextSessionId = 0L

    private var dictationState by mutableStateOf(DictationState.IDLE)

    /** Live mic loudness 0..1; main-thread only, rendered by the input view. */
    private var micLevel by mutableStateOf(0f)

    /** Separator for the line being dictated, until it is committed. */
    private var pendingSeparator: String? = null

    /**
     * Backspace ledger, Gboard-style: the lengths of each committed line
     * (separator included), never the text itself. One press reverts the
     * most recent entry while [expectedCursor] still verifies.
     */
    private val committedLines = ArrayDeque<CommittedLine>()

    /** True while a dictated partial is set as composing text. */
    private var partialActive = false

    /** Cursor position after our last ledger edit; null when unknown. */
    private var expectedCursor: Int? = null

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
        forgetLedger()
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
        if (inputViewActive) {
            inputViewActive = false
            stopDictation(keepTrailingText = true)
        }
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
        discardPartial(finishingSession?.connection)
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
            discardPartial((stopping ?: finishingSession)?.connection)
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
                        discardPartial(stopping.connection)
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

    private fun onPartialText(id: Long, text: String) {
        val connection = activeSession?.takeIf { it.id == id }?.connection ?: return
        if (connection !== currentInputConnection) return
        if (text.isEmpty()) {
            discardPartial(connection)
        } else {
            partialActive = connection.setComposingText(
                separatorForCurrentField(connection) + text,
                1
            )
        }
    }

    private fun onFinalLine(id: Long, text: String) {
        val session = activeSession ?: finishingSession ?: return
        val connection = session.connection
        if (session.id != id || connection !== currentInputConnection) return
        if (text.isEmpty()) {
            discardPartial(connection)
            return
        }
        val separator = separatorForCurrentField(connection)
        if (connection.commitText(separator + text, 1)) {
            // Backspace remembers only lengths, never the text.
            committedLines.addLast(
                CommittedLine(textLength = text.length, separatorLength = separator.length)
            )
            expectedCursor = cursorPosition(connection)
        }
        partialActive = false
        pendingSeparator = null
    }

    private fun discardPartial(connection: InputConnection?) {
        if (partialActive && connection != null && connection === currentInputConnection) {
            connection.commitText("", 1)
        }
        partialActive = false
        pendingSeparator = null
    }

    private fun separatorForCurrentField(connection: InputConnection): String {
        pendingSeparator?.let { return it }
        return TextJoining.leadingSeparator(connection.getTextBeforeCursor(1, 0))
            .also { pendingSeparator = it }
    }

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

    /**
     * Gboard's backspace design: what this keyboard itself inserted is
     * reverted whole — live partial first, then selection, then the last
     * committed line — and once nothing of ours applies, deletion continues
     * word by word through the text that was already in the field. The pure
     * decision tree lives in [Backspace.decide].
     */
    private fun deleteBackwards() {
        val ic = currentInputConnection ?: return
        val decision = Backspace.decide(
            partialActive = partialActive,
            hasSelection = !ic.getSelectedText(0).isNullOrEmpty(),
            lastCommitted = committedLines.lastOrNull(),
            cursorVerified = expectedCursor != null && cursorPosition(ic) == expectedCursor,
            textBeforeCursor = textBeforeCursor(ic)
        )
        when (decision) {
            Backspace.Decision.DiscardPartial -> {
                // An empty commit replaces (removes) the composing region in
                // one shot, discarding the whole unstable partial.
                discardPartial(ic)
            }

            Backspace.Decision.DeleteSelection -> {
                // commitText("") is the documented way to delete selected text.
                ic.commitText("", 1)
                // The selection removed text our ledger still claims.
                forgetLedger()
            }

            is Backspace.Decision.RevertLine -> {
                ic.beginBatchEdit()
                // Armor only: a live partial took the branch above, so there
                // is no composing region left to finalize here.
                ic.finishComposingText()
                // One edit removes the line and the separator we prepended,
                // like Gboard reverting a committed word with its separator.
                ic.deleteSurroundingText(decision.length, 0)
                ic.endBatchEdit()
                committedLines.removeLast()
                expectedCursor = expectedCursor?.minus(decision.length)
            }

            is Backspace.Decision.DeleteWord -> {
                // Nothing of ours is left — or the ledger no longer matches
                // the field — so backspace keeps going through the text that
                // was there before our lines, one word per press.
                forgetLedger()
                if (decision.length > 0) {
                    // Char lengths from the window scan, which never splits a
                    // surrogate pair; a single edit removes the whole word.
                    ic.deleteSurroundingText(decision.length, 0)
                }
            }
        }
    }

    /**
     * Text before the cursor, fetched in growing windows until a fetch comes
     * back shorter than requested (the start of the field was reached), so a
     * word longer than one window is still measured whole — the same walk
     * LatinIME's `deleteWord` does.
     */
    private fun textBeforeCursor(ic: InputConnection): CharSequence? {
        var window = WORD_WINDOW_CHARS
        while (true) {
            val text = ic.getTextBeforeCursor(window, 0) ?: return null
            if (text.length < window || window >= WORD_WINDOW_MAX_CHARS) return text
            window *= 2
        }
    }

    /** Drops all backspace history: it no longer matches the field. */
    private fun forgetLedger() {
        committedLines.clear()
        expectedCursor = null
    }

    /**
     * The absolute cursor position, or null when the editor will not tell us
     * (no extracted text, or a selection). This is the ledger's Google-style
     * verification: after each committed line we record where our edit left
     * the cursor, and backspace may only revert history while it is still
     * there. Anything else means the user or the app changed the field.
     */
    private fun cursorPosition(ic: InputConnection): Int? {
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        if (extracted.selectionStart < 0 || extracted.selectionStart != extracted.selectionEnd) {
            return null
        }
        return extracted.startOffset + extracted.selectionEnd
    }

    private fun performEnter() {
        val ic = currentInputConnection ?: return
        // The app inserts (or acts on) the newline itself, so our recorded
        // lengths and cursor position no longer describe the field.
        forgetLedger()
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
