package dev.youdroid.mobideck.domain.remote

/** One step of remote typing: delete [backspaces] characters on the desktop, then type [text]. */
data class TypingEdit(val backspaces: Int, val text: String) {
    val isEmpty: Boolean get() = backspaces == 0 && text.isEmpty()
}

/**
 * Turns what the soft keyboard does to a hidden text field into desktop keystrokes.
 *
 * The field always starts with [SENTINEL], so Backspace on an "empty" field still reaches us as an
 * edit (an empty field gets no delete from most keyboards). Each change is diffed against the
 * previous text: the common prefix stays, the rest of the old text becomes Backspaces and the rest
 * of the new text is typed. That way autocorrect ("teh" → "the ") and word suggestions are
 * replayed faithfully on the computer. Pure; tested on the JVM.
 */
object RemoteTyping {
    /** Two zero-width spaces: invisible, and never sent. */
    const val SENTINEL = "​​"

    /** Reset the field once it holds this much, so diffs stay small. */
    const val MAX_BUFFER = 64

    /** Never send more than this many Backspaces for one edit (a wiped field isn't a wiped document). */
    const val MAX_BACKSPACES = 32

    data class Result(val edit: TypingEdit, val resetField: Boolean)

    fun diff(old: String, new: String): Result {
        var prefix = old.commonPrefixWith(new).length
        // Never split a surrogate pair: back off to the pair's start.
        if (prefix > 0 && prefix < old.length && Character.isLowSurrogate(old[prefix])) prefix--
        val removed = old.substring(prefix)
        val added = new.substring(prefix)
        val backspaces = removed.codePointCount(0, removed.length).coerceAtMost(MAX_BACKSPACES)
        val text = added.filter { it != SENTINEL_CHAR && isTypeableChar(it) }
        val reset = !new.startsWith(SENTINEL) || new.length - SENTINEL.length >= MAX_BUFFER || '\n' in added
        return Result(TypingEdit(backspaces, text), reset)
    }

    /** Splits text into `typeText`-sized pieces (≤ [RemoteInputRules.MAX_TYPE_TEXT]), never inside a surrogate pair. */
    fun chunks(text: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = (start + RemoteInputRules.MAX_TYPE_TEXT).coerceAtMost(text.length)
            if (end < text.length && Character.isLowSurrogate(text[end])) end--
            out += text.substring(start, end)
            start = end
        }
        return out
    }

    /**
     * With a modifier held, a single letter/digit becomes a shortcut (`typeKey`, e.g. cmd+c) instead
     * of text. Returns the key name, or null when [text] isn't one key.
     */
    fun shortcutKey(text: String): String? {
        if (text.length != 1) return null
        val key = text.lowercase()
        return key.takeIf { it in RemoteInputRules.TYPE_KEY_NAMES }
    }

    private const val SENTINEL_CHAR = '​'

    private fun isTypeableChar(c: Char): Boolean = (c >= ' ' && c != '\u007f') || c == '\n' || c == '\t'
}
