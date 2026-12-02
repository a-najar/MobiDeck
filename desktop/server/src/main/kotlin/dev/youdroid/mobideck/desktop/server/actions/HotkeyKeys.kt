package dev.youdroid.mobideck.desktop.server.actions

import dev.youdroid.mobideck.desktop.server.input.Modifier

// Hotkey whitelist. Reference: desktop-companion/src/actions/keys.ts. Every token that can reach
// an AppleScript or SendKeys string comes from these tables, never from the config file directly —
// that is what makes hotkeys injection-proof.

/** A key macOS presses either by typing a character or by virtual key code. */
sealed interface MacKey {
    data class Keystroke(val character: String) : MacKey

    data class KeyCode(val code: Int) : MacKey
}

/** A validated hotkey: unique modifiers plus exactly one non-modifier key (lower case). */
data class SplitHotkey(val modifiers: List<Modifier>, val key: String)

/** Splitting result: the hotkey, or the reason it is malformed. */
sealed interface HotkeySplit {
    data class Ok(val hotkey: SplitHotkey) : HotkeySplit

    data class Invalid(val reason: String) : HotkeySplit
}

object HotkeyKeys {
    /** AppleScript `using {…}` terms. `win` maps to ⌘, the key in the same physical position. */
    val MAC_MODIFIERS: Map<Modifier, String> = mapOf(
        Modifier.Cmd to "command down",
        Modifier.Win to "command down",
        Modifier.Ctrl to "control down",
        Modifier.Alt to "option down",
        Modifier.Shift to "shift down",
    )

    /** SendKeys prefixes. SendKeys cannot press the Windows key, so cmd/win are absent on purpose. */
    val WINDOWS_MODIFIERS: Map<Modifier, String> = mapOf(
        Modifier.Ctrl to "^",
        Modifier.Alt to "%",
        Modifier.Shift to "+",
    )

    private val LETTERS = ('a'..'z').map(Char::toString)
    private val DIGITS = ('0'..'9').map(Char::toString)

    // Punctuation used by common shortcuts (cmd-[ back, cmd-/ comment). Safe inside an AppleScript
    // string literal; SendKeys needs brackets in braces.
    private val PUNCTUATION = mapOf("[" to "{[}", "]" to "{]}", "/" to "/")

    // macOS virtual key codes (HIToolbox Events.h). F21–F24 do not exist on macOS.
    private val MAC_FKEY_CODES = listOf(122, 120, 99, 118, 96, 97, 98, 100, 101, 109, 103, 111, 105, 107, 113, 106, 64, 79, 80, 90)

    private val MAC_NAMED = mapOf(
        "enter" to 36, "tab" to 48, "space" to 49, "escape" to 53, "backspace" to 51, "delete" to 117,
        "up" to 126, "down" to 125, "left" to 123, "right" to 124, "home" to 115, "end" to 119,
        "pageup" to 116, "pagedown" to 121,
    )

    private val WINDOWS_NAMED = mapOf(
        "enter" to "{ENTER}", "tab" to "{TAB}", "space" to " ", "escape" to "{ESC}",
        "backspace" to "{BACKSPACE}", "delete" to "{DELETE}", "up" to "{UP}", "down" to "{DOWN}",
        "left" to "{LEFT}", "right" to "{RIGHT}", "home" to "{HOME}", "end" to "{END}",
        "pageup" to "{PGUP}", "pagedown" to "{PGDN}",
    )

    private val FKEY = Regex("^f(\\d{1,2})$")

    /** All key names accepted in config, platform-independent. */
    val KEY_NAMES: Set<String> = buildSet {
        addAll(LETTERS)
        addAll(DIGITS)
        addAll(PUNCTUATION.keys)
        (1..24).forEach { add("f$it") }
        addAll(MAC_NAMED.keys)
    }

    fun modifierOf(token: String): Modifier? = Modifier.entries.firstOrNull { it.wire == token }

    fun macKey(name: String): MacKey? {
        if (name in LETTERS || name in DIGITS || name in PUNCTUATION) return MacKey.Keystroke(name)
        FKEY.matchEntire(name)?.let { match ->
            return MAC_FKEY_CODES.getOrNull(match.groupValues[1].toInt() - 1)?.let(MacKey::KeyCode)
        }
        return MAC_NAMED[name]?.let(MacKey::KeyCode)
    }

    fun windowsKey(name: String): String? {
        if (name in LETTERS || name in DIGITS) return name
        PUNCTUATION[name]?.let { return it }
        FKEY.matchEntire(name)?.let { match ->
            // SendKeys only knows F1–F16.
            val n = match.groupValues[1].toInt()
            return if (n in 1..16) "{F$n}" else null
        }
        return WINDOWS_NAMED[name]
    }

    /** Shape check only (platform-independent). */
    fun split(keys: List<String>): HotkeySplit {
        if (keys.isEmpty() || keys.size > MAX_HOTKEY_KEYS) return HotkeySplit.Invalid("must list 1 to $MAX_HOTKEY_KEYS keys")
        val seen = mutableSetOf<String>()
        val modifiers = mutableListOf<Modifier>()
        var key: String? = null
        for (raw in keys) {
            val token = raw.lowercase()
            if (!seen.add(token)) return HotkeySplit.Invalid("repeats \"$token\"")
            val modifier = modifierOf(token)
            when {
                modifier != null -> modifiers += modifier
                token in KEY_NAMES -> {
                    if (key != null) return HotkeySplit.Invalid(ONE_KEY)
                    key = token
                }
                else -> return HotkeySplit.Invalid("unknown key name \"${raw.take(UNKNOWN_KEY_ECHO)}\"")
            }
        }
        return key?.let { HotkeySplit.Ok(SplitHotkey(modifiers, it)) } ?: HotkeySplit.Invalid(ONE_KEY)
    }

    /** Why [hotkey] cannot run on [platform] (Mac or Windows), or null if it can. */
    fun unavailableReason(hotkey: SplitHotkey, platform: Platform): String? {
        if (platform == Platform.Mac) {
            return if (macKey(hotkey.key) != null) null else "\"${hotkey.key}\" does not exist on macOS"
        }
        hotkey.modifiers.firstOrNull { it !in WINDOWS_MODIFIERS }?.let {
            return "\"${it.wire}\" cannot be simulated on Windows (SendKeys has no Windows/Command key)"
        }
        return if (windowsKey(hotkey.key) != null) null else "\"${hotkey.key}\" cannot be sent on Windows (SendKeys supports F1–F16)"
    }

    private const val MAX_HOTKEY_KEYS = 6
    private const val UNKNOWN_KEY_ECHO = 24
    private const val ONE_KEY = "must contain exactly one non-modifier key"
}
