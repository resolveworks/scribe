package works.resolve.scribe.ime

import android.view.inputmethod.EditorInfo

//
// Pure policy helpers for the IME. Kept free of Android object graphs so
// they are trivially unit-testable; the service feeds them plain values
// from android.view.inputmethod.EditorInfo and the input connection.
//

/**
 * Decides what separator to place before a dictated segment, given the text
 * that already sits before the cursor. An empty string means
 * "no separator needed". When the editor will not tell us the preceding text
 * we insert nothing, which is the least surprising fallback.
 */
object TextJoining {
    fun leadingSeparator(textBeforeCursor: CharSequence?): String {
        if (textBeforeCursor.isNullOrEmpty()) return ""
        return if (textBeforeCursor.last().isWhitespace()) "" else " "
    }
}

/** Main-thread edit state for one dictation session. Segment results arrive in order. */
internal class DictationEdits {
    var composingSegment: Long? = null
    private var discardedSegment: Long? = null

    /** Offline finals have no live segment to discard. */
    fun accepts(segmentId: Long?): Boolean = segmentId == null || segmentId != discardedSegment

    /** Suppress further results while the caller clears the composing text. */
    fun cancelComposingSegment(): Boolean {
        discardedSegment = composingSegment ?: return false
        return true
    }
}

/** Decides how the enter key should behave for a given `EditorInfo`. */
object EditorActions {

    sealed interface Decision {
        data class Perform(val actionId: Int) : Decision
        data object SendEnterKey : Decision
    }

    /**
     * A custom action declared via `EditorInfo.actionLabel` + `actionId`
     * (set by editors like `setImeActionLabel`) wins over `imeOptions`.
     */
    fun decide(actionId: Int, actionLabel: CharSequence?, imeOptions: Int): Decision {
        if (actionId != EditorInfo.IME_ACTION_NONE &&
            actionId != EditorInfo.IME_ACTION_UNSPECIFIED &&
            !actionLabel.isNullOrEmpty()
        ) {
            return Decision.Perform(actionId)
        }
        return decide(imeOptions)
    }

    fun decide(imeOptions: Int): Decision {
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return Decision.SendEnterKey
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        return when (action) {
            EditorInfo.IME_ACTION_NONE,
            EditorInfo.IME_ACTION_UNSPECIFIED
            -> Decision.SendEnterKey

            else -> Decision.Perform(action)
        }
    }
}
