package dev.youdroid.mobideck.desktop.server.actions

import java.net.IDN

/**
 * `openUrl` URL check and normalisation. Reference: `normaliseHttpUrl` in
 * desktop-companion/src/actions/validate.ts, which returns the WHATWG `URL.href`. This follows the
 * WHATWG parser for the parts profile.json URLs hit: lower-case scheme and host (IDN to punycode),
 * the default port dropped, an empty path becoming `/`, backslashes as slashes, and each
 * component percent-encoded with its WHATWG encode set (UTF-8). Only absolute http(s) URLs with a
 * host are accepted.
 */
object HttpUrls {
    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
    private val PORT = Regex("^\\d*$")
    private const val MAX_PORT = 65_535

    // WHATWG percent-encode sets (beyond C0 controls and non-ASCII, which always encode).
    private const val FRAGMENT_SET = " \"<>`"
    private const val QUERY_SET = " \"#<>'" // special-scheme query set
    private const val PATH_SET = " \"#<>?^`{}"
    private const val USERINFO_SET = "$PATH_SET/:;=@[\\]^|"
    private const val FORBIDDEN_HOST = " #%/:<>?@[\\]^|"

    fun normalise(raw: String): String? {
        if (hasControlChars(raw)) return null
        val trimmed = raw.trim(' ')
        val scheme = SCHEME.find(trimmed)?.groupValues?.get(1)?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        // Special schemes ignore any number of slashes (and backslashes) after the colon.
        val afterScheme = trimmed.substring(scheme.length + 1).trimStart('/', '\\')
        val authorityEnd = afterScheme.indexOfFirst { it in "/\\?#" }.let { if (it < 0) afterScheme.length else it }
        val authority = afterScheme.substring(0, authorityEnd)
        val at = authority.lastIndexOf('@')
        val userInfo = if (at < 0) null else authority.substring(0, at)
        val hostAndPort = authority.substring(at + 1)
        val host = normaliseHost(hostAndPort.substringBefore(':')) ?: return null
        val port = normalisePort(hostAndPort.substringAfter(':', ""), scheme) ?: return null
        val rest = afterScheme.substring(authorityEnd)
        val fragmentAt = rest.indexOf('#').let { if (it < 0) rest.length else it }
        val queryAt = rest.substring(0, fragmentAt).indexOf('?').let { if (it < 0) fragmentAt else it }
        val path = rest.substring(0, queryAt).replace('\\', '/')
        return buildString {
            append(scheme).append("://")
            userInfo?.let { info ->
                // Username and password are encoded separately; the first ':' divides them.
                append(info.split(':', limit = 2).joinToString(":") { percentEncode(it, USERINFO_SET) }).append('@')
            }
            append(host)
            if (port.isNotEmpty()) append(':').append(port)
            append(if (path.isEmpty()) "/" else percentEncode(path, PATH_SET))
            if (queryAt < fragmentAt) append('?').append(percentEncode(rest.substring(queryAt + 1, fragmentAt), QUERY_SET))
            if (fragmentAt < rest.length) append('#').append(percentEncode(rest.substring(fragmentAt + 1), FRAGMENT_SET))
        }
    }

    private fun normaliseHost(host: String): String? {
        if (host.isEmpty()) return null
        val ascii = try {
            IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase()
        } catch (_: IllegalArgumentException) {
            return null
        }
        return ascii.takeIf { it.isNotEmpty() && it.none { ch -> ch in FORBIDDEN_HOST } }
    }

    /** "" for none / the default port, the canonical number otherwise, null when invalid. */
    private fun normalisePort(port: String, scheme: String): String? {
        if (!PORT.matches(port)) return null
        if (port.isEmpty()) return ""
        val number = port.trimStart('0').ifEmpty { "0" }.toIntOrNull()?.takeIf { it <= MAX_PORT } ?: return null
        val default = if (scheme == "https") 443 else 80
        return if (number == default) "" else number.toString()
    }

    private fun percentEncode(text: String, encodeSet: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val char = String(Character.toChars(codePoint))
            if (codePoint > 0x7e || codePoint < 0x20 || char[0] in encodeSet) {
                char.toByteArray(Charsets.UTF_8).forEach { append("%%%02X".format(it.toInt() and 0xff)) }
            } else {
                append(char)
            }
            i += Character.charCount(codePoint)
        }
    }
}
