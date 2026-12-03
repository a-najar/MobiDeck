package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.ActionValidator

/**
 * Shape check of the picker's parameters before any builder sees them. Reference:
 * `parseActionParams` in desktop-companion/src/action-catalog.ts — same limits, key names lower-cased,
 * control characters refused (multi-line fields may hold tab and newline). The builders check meaning.
 */
object ActionParamsCheck {
    const val MAX_PARAM_LABEL = 256
    const val MAX_PICKED_PATH = 1024
    private const val MAX_KEYS = 6
    private const val MAX_KEY_NAME = 16
    private const val MAX_PLAYER = 32
    private const val MAX_SNIPPET = 64
    private const val MAX_CLIP = 2
    private const val MAX_PEER = 36

    /** The params with key names lower-cased, or null for anything malformed. */
    fun check(params: ActionParams): ActionParams? {
        val keys = params.keys?.let { keys ->
            if (keys.isEmpty() || keys.size > MAX_KEYS) return null
            if (!keys.all { it.isNotEmpty() && it.length <= MAX_KEY_NAME && !hasControl(it) }) return null
            keys.map(String::lowercase)
        }
        val ok = singleLine(params.label, MAX_PARAM_LABEL) &&
            multiLine(params.text, ActionValidator.MAX_TEXT_LENGTH) &&
            singleLine(params.url, ActionValidator.MAX_URL_LENGTH) &&
            singleLine(params.path, MAX_PICKED_PATH) &&
            multiLine(params.command, ActionValidator.MAX_SHELL_LENGTH) &&
            singleLine(params.player, MAX_PLAYER) &&
            multiLine(params.snippet, MAX_SNIPPET) &&
            multiLine(params.clip, MAX_CLIP) &&
            singleLine(params.peer, MAX_PEER)
        return if (ok) params.copy(keys = keys) else null
    }

    private fun singleLine(value: String?, max: Int): Boolean = value == null || (value.length <= max && !hasControl(normaliseNewlines(value)))

    private fun multiLine(value: String?, max: Int): Boolean = value == null || (value.length <= max && !hasControlExceptTabNewline(normaliseNewlines(value)))
}

internal fun normaliseNewlines(text: String): String = text.replace(CRLF, "\n")

internal fun hasControl(text: String): Boolean = text.any { it.code < 0x20 || it.code == 0x7f }

/** Multi-line fields: tab and newline are fine, other control characters are not. */
internal fun hasControlExceptTabNewline(text: String): Boolean = text.any { (it.code < 0x20 && it != '\t' && it != '\n') || it.code == 0x7f }

private val CRLF = Regex("\r\n?")
