package dev.youdroid.mobideck.desktop.server.deck

// Hotkey vocabulary, platform-independent part. Reference: desktop-companion/src/actions/keys.ts
// (`KEY_NAMES`, `MODIFIER_NAMES`, `splitHotkey`). The per-platform key tables (AppleScript key codes,
// SendKeys) belong to the command builder in `actions/`; the session (typeKey validation) and the
// automatic key icon only need the names.

val MODIFIER_NAMES: Set<String> = setOf("cmd", "ctrl", "alt", "shift", "win")

/** All key names accepted in profile.json and in `typeKey`, lowercase. */
val KEY_NAMES: Set<String> = buildSet {
    addAll(('a'..'z').map(Char::toString))
    addAll(('0'..'9').map(Char::toString))
    addAll(listOf("[", "]", "/"))
    addAll((1..24).map { "f$it" })
    addAll(listOf("enter", "tab", "space", "escape", "backspace", "delete", "up", "down", "left", "right", "home", "end", "pageup", "pagedown"))
}

data class SplitHotkey(val modifiers: List<String>, val key: String)

/** Shape check only. Returns the split hotkey, or the reason it is malformed. */
fun splitHotkey(keys: List<String>): Result<SplitHotkey> {
    fun fail(reason: String) = Result.failure<SplitHotkey>(IllegalArgumentException(reason))
    if (keys.isEmpty() || keys.size > MAX_HOTKEY_KEYS) return fail("must list 1 to $MAX_HOTKEY_KEYS keys")
    val seen = mutableSetOf<String>()
    val modifiers = mutableListOf<String>()
    var key: String? = null
    for (raw in keys) {
        val token = raw.lowercase()
        if (!seen.add(token)) return fail("repeats \"$token\"")
        when {
            token in MODIFIER_NAMES -> modifiers += token
            token in KEY_NAMES -> {
                if (key != null) return fail("must contain exactly one non-modifier key")
                key = token
            }
            else -> return fail("unknown key name \"${raw.take(24)}\"")
        }
    }
    return key?.let { Result.success(SplitHotkey(modifiers, it)) } ?: fail("must contain exactly one non-modifier key")
}

private const val MAX_HOTKEY_KEYS = 6
