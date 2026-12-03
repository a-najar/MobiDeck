package dev.youdroid.mobideck.desktop.app.editor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The inspector's label / glyph draft (review: typed text was lost when another key was clicked). */
class CommitDraftTest {
    @Test
    fun `typed text is pending until committed, once`() {
        val draft = CommitDraft("Play")
        assertNull(draft.pending())
        draft.text = "Zoom"
        assertEquals("Zoom", draft.pending())
        assertNull(draft.pending(), "committed once, not again on the next blur")
    }

    @Test
    fun `a new saved value replaces the text only when nothing unsaved was typed`() {
        val draft = CommitDraft("Play")
        draft.sync("Reloaded")
        assertEquals("Reloaded", draft.text)

        draft.text = "Typing"
        draft.sync("Changed elsewhere")
        assertEquals("Typing", draft.text, "a reload does not wipe what the user is typing")
        assertEquals("Typing", draft.pending())
    }

    @Test
    fun `a refused commit falls back to the saved value`() {
        val draft = CommitDraft("Play")
        draft.text = "x".repeat(40)
        draft.pending() // the edit was refused: the value stays "Play"
        draft.sync("Play")
        assertEquals("Play", draft.text)
    }
}
