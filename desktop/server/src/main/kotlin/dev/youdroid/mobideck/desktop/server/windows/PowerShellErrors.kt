package dev.youdroid.mobideck.desktop.server.windows

// Phase 7 review fix: Windows PowerShell 5.1 writes its error stream as CLIXML ("#< CLIXML" and an
// <Objs> document) when it runs non-interactively with stderr redirected and the command came in
// through -EncodedCommand ("minishell" mode); `-OutputFormat Text` does not change that in 5.1. Every
// Windows edge meets all three conditions (PowerShell.kt), so without this the phone and Settings
// would show "#< CLIXML" instead of the error. The reference used -Command and never saw it.

/** Turns PowerShell's CLIXML error stream back into the text it would have printed. Pure. */
object PowerShellErrors {
    const val CLIXML_HEADER = "#< CLIXML"

    private val ERROR_STRING = Regex("""<S S="Error">(.*?)</S>""", RegexOption.DOT_MATCHES_ALL)

    /** XmlConvert-style escapes the serializer uses for control characters (`_x000D__x000A_` = CR LF). */
    private val CHAR_ESCAPE = Regex("_x([0-9A-Fa-f]{4})_")
    private val NUMERIC_ENTITY = Regex("&#(x[0-9A-Fa-f]+|[0-9]+);")

    /**
     * [stderr] unchanged when it is not CLIXML; else any plain text before the header followed by the
     * error records' text (progress and other records dropped), e.g.
     * `"Start-Process : This command cannot be run…\r\nAt line:1 char:1\r\n"`.
     */
    fun readable(stderr: String): String {
        val at = stderr.indexOf(CLIXML_HEADER)
        if (at < 0) return stderr
        val xml = stderr.substring(at + CLIXML_HEADER.length)
        val errors = ERROR_STRING.findAll(xml).joinToString("") { decode(it.groupValues[1]) }
        return stderr.substring(0, at) + errors
    }

    /** XML entities are the outer layer, the `_xHHHH_` escapes the inner one. */
    private fun decode(text: String): String {
        val unescapedXml = NUMERIC_ENTITY.replace(text) { match ->
            val value = match.groupValues[1]
            runCatching {
                val code = if (value.startsWith("x")) value.substring(1).toInt(16) else value.toInt()
                String(Character.toChars(code))
            }.getOrDefault(match.value)
        }
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        return CHAR_ESCAPE.replace(unescapedXml) { it.groupValues[1].toInt(16).toChar().toString() }
    }
}
