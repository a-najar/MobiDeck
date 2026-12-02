package dev.youdroid.mobideck.desktop.server.actions

import java.time.LocalDateTime
import kotlin.coroutines.cancellation.CancellationException

/** One profile snippet (profile.json `snippets[]`): its id and template text. */
data class SnippetTemplate(val id: String, val name: String, val text: String)

/** Expansion / preparation result: the text (or action) to run, or why the press fails. */
sealed interface Expansion {
    data class Ok(val text: String) : Expansion

    data class Failed(val message: String) : Expansion
}

/**
 * v1.4 snippet templates and their press-time expansion. Reference:
 * desktop-companion/src/snippets/config.ts (`parseSnippetTemplate`) and snippets/expand.ts.
 *
 * - `{date}` → 2026-03-07, `{time}` → 09:05 (24 h), `{datetime}` → both, in local time of the
 *   injected `now` (never the real clock here).
 * - `{clipboard}` → the clipboard's current text, read at most once per expansion; control
 *   characters other than newline and tab are dropped so a pasted terminal escape can't become a
 *   keystroke.
 * - `{{` / `}}` are literal braces.
 */
object SnippetExpansion {
    val PLACEHOLDERS = listOf("date", "time", "datetime", "clipboard")

    sealed interface Part {
        data class Literal(val text: String) : Part

        data class Placeholder(val name: String) : Part
    }

    sealed interface Template {
        data class Parsed(val parts: List<Part>) : Template

        data class Invalid(val message: String) : Template
    }

    fun parseTemplate(text: String): Template {
        val parts = mutableListOf<Part>()
        val literal = StringBuilder()
        fun flush() {
            if (literal.isNotEmpty()) parts += Part.Literal(literal.toString())
            literal.clear()
        }
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '{' && text.getOrNull(i + 1) == '{' -> literal.append('{').also { i++ }
                ch == '}' && text.getOrNull(i + 1) == '}' -> literal.append('}').also { i++ }
                ch == '{' -> {
                    val end = text.indexOf('}', i)
                    val name = if (end == -1) null else text.substring(i + 1, end)
                    if (name == null || name !in PLACEHOLDERS) {
                        return Template.Invalid(
                            "unknown placeholder at $i; use ${PLACEHOLDERS.joinToString(", ") { "{$it}" }} (or {{ for a literal brace)",
                        )
                    }
                    flush()
                    parts += Part.Placeholder(name)
                    i = end
                }
                ch == '}' -> return Template.Invalid("lone \"}\" at $i (write }} for a literal brace)")
                else -> literal.append(ch)
            }
            i++
        }
        flush()
        return Template.Parsed(parts)
    }

    fun formatDate(now: LocalDateTime): String = "%04d-%02d-%02d".format(now.year, now.monthValue, now.dayOfMonth)

    fun formatTime(now: LocalDateTime): String = "%02d:%02d".format(now.hour, now.minute)

    /** Clipboard text as it may be typed: CRLF → LF, other control characters dropped, capped. */
    fun typableClipboardText(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        return text.replace(Regex("\r\n?"), "\n")
            .filterNot { (it.code in 0x00..0x08) || (it.code in 0x0b..0x1f) || it.code == 0x7f }
            .take(ActionValidator.MAX_TEXT_LENGTH)
    }

    suspend fun expandText(template: String, now: LocalDateTime, readClipboard: (suspend () -> String?)?): Expansion {
        val parts = when (val parsed = parseTemplate(template)) {
            is Template.Invalid -> return Expansion.Failed("This snippet can't be typed: ${parsed.message}")
            is Template.Parsed -> parsed.parts
        }
        var clipboard: String? = null
        suspend fun clipboardText(): String = clipboard ?: readSafely(readClipboard).also { clipboard = it }
        val out = StringBuilder()
        for (part in parts) {
            when (part) {
                is Part.Literal -> out.append(part.text)
                is Part.Placeholder -> out.append(
                    when (part.name) {
                        "date" -> formatDate(now)
                        "time" -> formatTime(now)
                        "datetime" -> "${formatDate(now)} ${formatTime(now)}"
                        else -> clipboardText()
                    },
                )
            }
        }
        if (out.isEmpty()) return Expansion.Failed("This snippet is empty right now (is the clipboard empty?)")
        if (out.length > ActionValidator.MAX_TEXT_LENGTH) {
            return Expansion.Failed("This snippet is longer than ${ActionValidator.MAX_TEXT_LENGTH} characters once expanded")
        }
        return Expansion.Ok(out.toString())
    }

    suspend fun expand(snippets: List<SnippetTemplate>?, id: String, now: LocalDateTime, readClipboard: (suspend () -> String?)?): Expansion {
        val snippet = snippets?.firstOrNull { it.id == id } ?: return Expansion.Failed("This snippet no longer exists on the computer")
        return expandText(snippet.text, now, readClipboard)
    }

    // An unreadable clipboard becomes empty text, as in the reference.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun readSafely(read: (suspend () -> String?)?): String = try {
        typableClipboardText(read?.invoke())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ""
    }
}
