package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.Platform

/** Display forms of hotkeys and shell-safe paths. Reference: action-catalog.ts `formatShortcut`, `shellQuote`. */
object ShortcutText {
    private val MODIFIER_ORDER = listOf("ctrl", "alt", "shift", "cmd", "win")
    private val MAC_SYMBOLS = mapOf("ctrl" to "⌃", "alt" to "⌥", "shift" to "⇧", "cmd" to "⌘", "win" to "⌘")
    private val WINDOWS_NAMES = mapOf("ctrl" to "Ctrl", "alt" to "Alt", "shift" to "Shift", "cmd" to "Win", "win" to "Win")
    private val KEY_TEXT = mapOf(
        "enter" to "Enter", "tab" to "Tab", "space" to "Space", "escape" to "Esc", "backspace" to "Backspace",
        "delete" to "Delete", "up" to "↑", "down" to "↓", "left" to "←", "right" to "→", "home" to "Home",
        "end" to "End", "pageup" to "PgUp", "pagedown" to "PgDn",
    )

    /** "⌘⇧4"-style on macOS ("⇧⌘4": modifiers in ctrl, alt, shift, cmd order), "Ctrl+Shift+S" elsewhere. */
    fun format(keys: List<String>, platform: Platform): String {
        val mods = keys.filter { it in MODIFIER_ORDER }.sortedBy(MODIFIER_ORDER::indexOf)
        val rest = keys.filterNot { it in MODIFIER_ORDER }.map { KEY_TEXT[it] ?: it.uppercase() }
        return if (platform == Platform.Mac) {
            (mods.map { MAC_SYMBOLS[it] ?: it } + rest).joinToString("")
        } else {
            (mods.map { WINDOWS_NAMES[it] ?: it } + rest).joinToString("+")
        }
    }

    /** POSIX single-quoting: the only way a path reaches a shell string, and it cannot break out. */
    fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"
}
