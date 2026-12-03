package dev.youdroid.mobideck.desktop.server.clipboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The helper cases of desktop-companion/src/clipboard/history.test.ts. */
class ClipboardHistoryRulesTest {
    @Test
    fun `previews are one trimmed line of at most 24 chars, never splitting an emoji`() {
        assertEquals("hello world", ClipboardHistoryRules.preview("  hello\n  world  "))
        assertEquals("x".repeat(24), ClipboardHistoryRules.preview("x".repeat(24)))
        val long = ClipboardHistoryRules.preview("The quick brown fox jumps over the lazy dog")
        assertEquals("The quick brown fox jum…", long)
        val emoji = ClipboardHistoryRules.preview("a".repeat(22) + "👍🏽👍🏽")
        assertTrue(emoji.length <= 24)
        assertFalse(Character.isHighSurrogate(emoji[emoji.length - 2]), emoji)
        assertEquals("a b", ClipboardHistoryRules.preview("a  b"), "JavaScript's \\s includes Unicode spaces")
    }

    @Test
    fun `keeps non-blank text of at most 2000 chars`() {
        assertTrue(ClipboardHistoryRules.isKeepable("a"))
        assertFalse(ClipboardHistoryRules.isKeepable("   \n"))
        assertFalse(ClipboardHistoryRules.isKeepable(null))
        assertFalse(ClipboardHistoryRules.isKeepable("a".repeat(2001)))
    }

    @Test
    fun `adds newest first, moves a re-copied item to the front, and caps`() {
        assertEquals(listOf("c", "b", "a"), ClipboardHistoryRules.add(listOf("b", "a"), "c", 3))
        assertEquals(listOf("a", "b"), ClipboardHistoryRules.add(listOf("b", "a"), "a", 3))
        assertEquals(listOf("d", "c", "b"), ClipboardHistoryRules.add(listOf("c", "b", "a"), "d", 3))
    }
}
