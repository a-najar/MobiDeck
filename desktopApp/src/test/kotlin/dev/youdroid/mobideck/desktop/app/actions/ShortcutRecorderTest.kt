package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.app.actions.ShortcutRecorder.KeyPress
import dev.youdroid.mobideck.desktop.app.actions.ShortcutRecorder.Result
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.ShortcutText
import dev.youdroid.mobideck.desktop.server.deck.KEY_NAMES
import dev.youdroid.mobideck.desktop.server.deck.splitHotkey
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of desktop-companion/app/shortcut.test.ts. */
class ShortcutRecorderTest {
    @Test
    fun `maps physical keys to profile json key names (layout-independent)`() {
        assertEquals("a", ShortcutRecorder.keyNameForCode("KeyA"))
        assertEquals("4", ShortcutRecorder.keyNameForCode("Digit4"))
        assertEquals("7", ShortcutRecorder.keyNameForCode("Numpad7"))
        assertEquals("f12", ShortcutRecorder.keyNameForCode("F12"))
        assertEquals("f24", ShortcutRecorder.keyNameForCode("F24"))
        assertNull(ShortcutRecorder.keyNameForCode("F25"))
        assertEquals("up", ShortcutRecorder.keyNameForCode("ArrowUp"))
        assertEquals("[", ShortcutRecorder.keyNameForCode("BracketLeft"))
        assertEquals("enter", ShortcutRecorder.keyNameForCode("NumpadEnter"))
        assertNull(ShortcutRecorder.keyNameForCode("Semicolon"))
        assertNull(ShortcutRecorder.keyNameForCode("Backquote"))
    }

    @Test
    fun `every name it can produce is in the companion's key list`() {
        val codes = ('A'..'Z').map { "Key$it" } +
            ('0'..'9').flatMap { listOf("Digit$it", "Numpad$it") } +
            (1..24).map { "F$it" } +
            listOf(
                "Enter", "NumpadEnter", "Tab", "Space", "Escape", "Backspace", "Delete", "ArrowUp", "ArrowDown", "ArrowLeft",
                "ArrowRight", "Home", "End", "PageUp", "PageDown", "BracketLeft", "BracketRight", "Slash",
            )
        for (code in codes) {
            val name = ShortcutRecorder.keyNameForCode(code)
            assertTrue(name != null && name in KEY_NAMES, "$code → $name")
        }
    }

    @Test
    fun `records modifiers and key in a fixed order, meta is cmd on macOS`() {
        assertEquals(Result.Done(listOf("shift", "cmd", "4")), ShortcutRecorder.record(KeyPress("Digit4", meta = true, shift = true), Platform.Mac))
        assertEquals(Result.Done(listOf("ctrl", "alt", "s")), ShortcutRecorder.record(KeyPress("KeyS", ctrl = true, alt = true), Platform.Windows))
        assertEquals(Result.Done(listOf("f5")), ShortcutRecorder.record(KeyPress("F5"), Platform.Windows))
        assertEquals(Result.Done(listOf("alt", "e")), ShortcutRecorder.record(KeyPress("KeyE", "´", alt = true), Platform.Mac))
    }

    @Test
    fun `recorded shortcuts pass the same check the companion applies`() {
        listOf(
            KeyPress("KeyC", meta = true) to Platform.Mac,
            KeyPress("ArrowLeft", ctrl = true, shift = true) to Platform.Windows,
            KeyPress("F13") to Platform.Mac,
            KeyPress("Slash", ctrl = true) to Platform.Windows,
        ).forEach { (press, platform) ->
            val done = assertIs<Result.Done>(ShortcutRecorder.record(press, platform))
            assertTrue(splitHotkey(done.keys).isSuccess, done.keys.toString())
        }
    }

    @Test
    fun `modifier-only presses keep listening, unsupported keys explain why`() {
        assertEquals(Result.Pending(listOf("cmd")), ShortcutRecorder.record(KeyPress("MetaLeft", "Meta", meta = true), Platform.Mac))
        assertEquals(Result.Pending(listOf("ctrl", "shift")), ShortcutRecorder.record(KeyPress("ShiftRight", "Shift", ctrl = true, shift = true), Platform.Windows))
        assertIs<Result.Unsupported>(ShortcutRecorder.record(KeyPress("Semicolon", ";", ctrl = true), Platform.Mac))
        val win = assertIs<Result.Unsupported>(ShortcutRecorder.record(KeyPress("KeyD", meta = true), Platform.Windows))
        assertTrue(win.message.contains("Windows key"))
        assertIs<Result.Unsupported>(ShortcutRecorder.record(KeyPress("F17"), Platform.Windows))
        assertIs<Result.Unsupported>(ShortcutRecorder.record(KeyPress("F21"), Platform.Mac))
    }

    @Test
    fun `formats like the companion does`() {
        assertEquals("⇧⌘4", ShortcutText.format(listOf("cmd", "shift", "4"), Platform.Mac))
        assertEquals("Ctrl+Shift+S", ShortcutText.format(listOf("ctrl", "shift", "s"), Platform.Windows))
    }

    @Test
    fun `awt key codes map to web-style codes`() {
        assertEquals("KeyA", ShortcutRecorder.codeForAwtKey(KeyEvent.VK_A))
        assertEquals("Digit7", ShortcutRecorder.codeForAwtKey(KeyEvent.VK_7))
        assertEquals("F13", ShortcutRecorder.codeForAwtKey(KeyEvent.VK_F13))
        assertEquals("ArrowLeft", ShortcutRecorder.codeForAwtKey(KeyEvent.VK_LEFT))
        assertEquals("MetaLeft", ShortcutRecorder.codeForAwtKey(KeyEvent.VK_META))
        assertEquals(Result.Done(listOf("cmd", "c")), ShortcutRecorder.record(KeyPress(ShortcutRecorder.codeForAwtKey(KeyEvent.VK_C), meta = true), Platform.Mac))
    }
}
