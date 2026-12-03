package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.awt.event.KeyEvent as AwtKeyEvent

/**
 * Shortcut recorder: turns a key press in the window into hotkey key names (the names profile.json
 * uses). PURE. Reference: desktop-companion/app/renderer/shortcut.ts; the companion validates the
 * result again before anything is written.
 */
object ShortcutRecorder {
    /** The parts of a key press the recorder looks at; [code] is the web-style physical key ("KeyA", "F5"). */
    data class KeyPress(val code: String, val key: String = "", val meta: Boolean = false, val ctrl: Boolean = false, val alt: Boolean = false, val shift: Boolean = false)

    sealed interface Result {
        /** Only modifiers held so far: keep listening. [keys] are the modifiers, for live display. */
        data class Pending(val keys: List<String>) : Result

        data class Done(val keys: List<String>) : Result

        data class Unsupported(val message: String) : Result
    }

    private val NAMED_CODES = mapOf(
        "Enter" to "enter", "NumpadEnter" to "enter", "Tab" to "tab", "Space" to "space", "Escape" to "escape",
        "Backspace" to "backspace", "Delete" to "delete", "ArrowUp" to "up", "ArrowDown" to "down", "ArrowLeft" to "left",
        "ArrowRight" to "right", "Home" to "home", "End" to "end", "PageUp" to "pageup", "PageDown" to "pagedown",
        "BracketLeft" to "[", "BracketRight" to "]", "Slash" to "/",
    )
    private val MODIFIER_CODES = setOf(
        "MetaLeft", "MetaRight", "OSLeft", "OSRight", "ControlLeft", "ControlRight", "AltLeft", "AltRight",
        "ShiftLeft", "ShiftRight", "CapsLock", "Fn", "FnLock",
    )
    private val MODIFIER_KEYS = setOf("Meta", "Control", "Alt", "Shift")
    private val LETTER = Regex("^Key([A-Z])$")
    private val DIGIT = Regex("^(?:Digit|Numpad)([0-9])$")
    private val FKEY = Regex("^F([1-9]|1[0-9]|2[0-4])$")
    private val WINDOWS_HIGH_FKEYS = Regex("^f(1[7-9]|2[0-4])$")
    private val MAC_MISSING_FKEYS = Regex("^f(2[1-4])$")

    /** The key name for the physical key, or null if profile.json has no name for it. */
    fun keyNameForCode(code: String): String? {
        LETTER.find(code)?.let { return it.groupValues[1].lowercase() }
        DIGIT.find(code)?.let { return it.groupValues[1] }
        FKEY.find(code)?.let { return "f${it.groupValues[1]}" }
        return NAMED_CODES[code]
    }

    /** Modifier names in a fixed order (ctrl, alt, shift, then cmd/win). */
    private fun modifiers(press: KeyPress, platform: Platform): List<String> = buildList {
        if (press.ctrl) add("ctrl")
        if (press.alt) add("alt")
        if (press.shift) add("shift")
        if (press.meta) add(if (platform == Platform.Mac) "cmd" else "win")
    }

    fun record(press: KeyPress, platform: Platform): Result {
        val mods = modifiers(press, platform)
        if (press.code in MODIFIER_CODES || press.key in MODIFIER_KEYS) return Result.Pending(mods)
        val name = keyNameForCode(press.code)
            ?: return Result.Unsupported(
                "“${press.key.ifEmpty { press.code }}” can’t be used in a shortcut. Use letters, digits, F1–F24, arrows, Enter, Tab, Space, Esc, [ ] or /.",
            )
        if (platform == Platform.Windows && "win" in mods) return Result.Unsupported("The Windows key can’t be sent by MobiDeck. Use Ctrl, Alt and Shift.")
        if (platform == Platform.Windows && WINDOWS_HIGH_FKEYS.matches(name)) return Result.Unsupported("Windows can only receive F1–F16 from MobiDeck.")
        if (platform == Platform.Mac && MAC_MISSING_FKEYS.matches(name)) return Result.Unsupported("F21–F24 do not exist on macOS.")
        return Result.Done(mods + name)
    }

    private val AWT_NAMED = mapOf(
        AwtKeyEvent.VK_ENTER to "Enter", AwtKeyEvent.VK_TAB to "Tab", AwtKeyEvent.VK_SPACE to "Space",
        AwtKeyEvent.VK_ESCAPE to "Escape", AwtKeyEvent.VK_BACK_SPACE to "Backspace", AwtKeyEvent.VK_DELETE to "Delete",
        AwtKeyEvent.VK_UP to "ArrowUp", AwtKeyEvent.VK_DOWN to "ArrowDown", AwtKeyEvent.VK_LEFT to "ArrowLeft",
        AwtKeyEvent.VK_RIGHT to "ArrowRight", AwtKeyEvent.VK_HOME to "Home", AwtKeyEvent.VK_END to "End",
        AwtKeyEvent.VK_PAGE_UP to "PageUp", AwtKeyEvent.VK_PAGE_DOWN to "PageDown", AwtKeyEvent.VK_OPEN_BRACKET to "BracketLeft",
        AwtKeyEvent.VK_CLOSE_BRACKET to "BracketRight", AwtKeyEvent.VK_SLASH to "Slash", AwtKeyEvent.VK_META to "MetaLeft",
        AwtKeyEvent.VK_WINDOWS to "OSLeft", AwtKeyEvent.VK_CONTROL to "ControlLeft", AwtKeyEvent.VK_ALT to "AltLeft",
        AwtKeyEvent.VK_SHIFT to "ShiftLeft", AwtKeyEvent.VK_CAPS_LOCK to "CapsLock",
    )

    /** The web-style code of an AWT virtual key (Compose Desktop's `Key.nativeKeyCode`), or "" when unknown. */
    fun codeForAwtKey(vk: Int): String = when (vk) {
        in AwtKeyEvent.VK_A..AwtKeyEvent.VK_Z -> "Key${'A' + (vk - AwtKeyEvent.VK_A)}"
        in AwtKeyEvent.VK_0..AwtKeyEvent.VK_9 -> "Digit${vk - AwtKeyEvent.VK_0}"
        in AwtKeyEvent.VK_NUMPAD0..AwtKeyEvent.VK_NUMPAD9 -> "Numpad${vk - AwtKeyEvent.VK_NUMPAD0}"
        in AwtKeyEvent.VK_F1..AwtKeyEvent.VK_F12 -> "F${vk - AwtKeyEvent.VK_F1 + 1}"
        in AwtKeyEvent.VK_F13..AwtKeyEvent.VK_F24 -> "F${vk - AwtKeyEvent.VK_F13 + FIRST_HIGH_FKEY}"
        else -> AWT_NAMED[vk].orEmpty()
    }

    private const val FIRST_HIGH_FKEY = 13
}
