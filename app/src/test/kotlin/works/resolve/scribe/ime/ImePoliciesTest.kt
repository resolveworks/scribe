package works.resolve.scribe.ime

import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import works.resolve.scribe.ime.EditorActions.Decision

class TextJoiningTest {

    @Test
    fun noSeparatorForEmptyField() {
        assertEquals("", TextJoining.leadingSeparator(""))
    }

    @Test
    fun noSeparatorWhenNull() {
        assertEquals("", TextJoining.leadingSeparator(null))
    }

    @Test
    fun spaceAfterNonWhitespace() {
        assertEquals(" ", TextJoining.leadingSeparator("Hello"))
        assertEquals(" ", TextJoining.leadingSeparator("sentence."))
    }

    @Test
    fun noSeparatorAfterExistingWhitespace() {
        assertEquals("", TextJoining.leadingSeparator("Hello "))
        assertEquals("", TextJoining.leadingSeparator("one\t"))
        assertEquals("", TextJoining.leadingSeparator("\n"))
    }
}

class DictationEditsTest {

    @Test
    fun canceledSegmentStaysSuppressedAfterItsCompositionIsCleared() {
        val edits = DictationEdits()
        assertTrue(edits.accepts(0L))
        edits.composingSegment = 0L

        assertTrue(edits.cancelComposingSegment())
        edits.composingSegment = null
        assertFalse(edits.cancelComposingSegment())
        assertFalse(edits.accepts(0L))
        assertTrue(edits.accepts(1L))
    }

    @Test
    fun canCancelTheNextSegmentIndependently() {
        val edits = DictationEdits()
        edits.composingSegment = 0L
        assertTrue(edits.cancelComposingSegment())
        assertTrue(edits.accepts(1L))

        edits.composingSegment = 1L
        assertTrue(edits.cancelComposingSegment())
        assertFalse(edits.accepts(1L))
        assertTrue(edits.accepts(2L))
    }

    @Test
    fun backspaceWithNoPartialDoesNotSuppressAnUnseenResult() {
        val edits = DictationEdits()
        assertFalse(edits.cancelComposingSegment())
        assertTrue(edits.accepts(0L))
        assertTrue(edits.accepts(null))
    }

    @Test
    fun aNewSessionCanReuseSegmentIds() {
        val edits = DictationEdits()
        edits.composingSegment = 0L
        assertTrue(edits.cancelComposingSegment())
        assertTrue(DictationEdits().accepts(0L))
    }
}

class EditorActionsTest {

    @Test
    fun explicitActionIsPerformed() {
        val decision = EditorActions.decide(EditorInfo.IME_ACTION_SEND)
        assertEquals(Decision.Perform(EditorInfo.IME_ACTION_SEND), decision)
    }

    @Test
    fun searchAndDoneArePerformed() {
        assertEquals(
            Decision.Perform(EditorInfo.IME_ACTION_SEARCH),
            EditorActions.decide(EditorInfo.IME_ACTION_SEARCH)
        )
        assertEquals(
            Decision.Perform(EditorInfo.IME_ACTION_DONE),
            EditorActions.decide(EditorInfo.IME_ACTION_DONE)
        )
    }

    @Test
    fun noActionSendsEnterKey() {
        assertEquals(Decision.SendEnterKey, EditorActions.decide(EditorInfo.IME_ACTION_NONE))
    }

    @Test
    fun unspecifiedActionSendsEnterKey() {
        assertEquals(Decision.SendEnterKey, EditorActions.decide(EditorInfo.IME_ACTION_UNSPECIFIED))
    }

    @Test
    fun noEnterActionFlagSendsEnterKeyEvenWithAction() {
        val imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        assertEquals(Decision.SendEnterKey, EditorActions.decide(imeOptions))
    }

    @Test
    fun actionMaskedOutOfOtherFlags() {
        val imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NAVIGATE_NEXT
        assertEquals(Decision.Perform(EditorInfo.IME_ACTION_NEXT), EditorActions.decide(imeOptions))
    }

    @Test
    fun customActionLabelAndIdWinOverImeOptions() {
        val decision = EditorActions.decide(
            actionId = 42,
            actionLabel = "Go!",
            imeOptions = EditorInfo.IME_ACTION_DONE
        )
        assertEquals(Decision.Perform(42), decision)
    }

    @Test
    fun customActionWithNoneIdFallsBackToImeOptions() {
        val decision = EditorActions.decide(
            actionId = EditorInfo.IME_ACTION_NONE,
            actionLabel = "Go!",
            imeOptions = EditorInfo.IME_ACTION_DONE
        )
        assertEquals(Decision.Perform(EditorInfo.IME_ACTION_DONE), decision)
    }

    @Test
    fun customActionIdWithoutLabelFallsBackToImeOptions() {
        val decision = EditorActions.decide(
            actionId = 42,
            actionLabel = null,
            imeOptions = EditorInfo.IME_ACTION_DONE
        )
        assertEquals(Decision.Perform(EditorInfo.IME_ACTION_DONE), decision)
    }

    @Test
    fun customActionWithEmptyLabelFallsBackToImeOptions() {
        val decision = EditorActions.decide(
            actionId = 42,
            actionLabel = "",
            imeOptions = EditorInfo.IME_ACTION_SEND
        )
        assertEquals(Decision.Perform(EditorInfo.IME_ACTION_SEND), decision)
    }
}
