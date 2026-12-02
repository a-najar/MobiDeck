package dev.youdroid.mobideck.desktop.server.actions

import java.net.IDN

/**
 * `openUrl` URL check and normalisation. Reference: `normaliseHttpUrl` in
 * desktop-companion/src/actions/validate.ts, which returns the WHATWG `URL.href`. This follows the
 * WHATWG parser for the parts profile.json URLs hit: lower-case scheme and host (IDN to punycode),
 * the default port dropped, an empty path becoming `/`, backslashes as slashes, and each
 * component percent-encoded with its WHATWG encode set (UTF-8), percent-encoded hosts decoded
 * and bracketed IPv6 hosts in their canonical compressed form. Only absolute http(s) URLs with a
 * host are accepted. Not ported yet: the WHATWG IPv4 shorthand (`http://127.1/`), see the plan's
 * follow-ups.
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
        val (rawHost, rawPort) = splitHostAndPort(hostAndPort) ?: return null
        val host = (if (rawHost.startsWith('[')) normaliseIpv6Host(rawHost) else normaliseHost(rawHost)) ?: return null
        val port = normalisePort(rawPort, scheme) ?: return null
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

    /** `[v6]:port` splits after the bracket; anything else at the first ':'. Null when malformed. */
    private fun splitHostAndPort(hostAndPort: String): Pair<String, String>? {
        if (!hostAndPort.startsWith('[')) return hostAndPort.substringBefore(':') to hostAndPort.substringAfter(':', "")
        val close = hostAndPort.indexOf(']')
        if (close < 0) return null
        val after = hostAndPort.substring(close + 1)
        if (after.isNotEmpty() && !after.startsWith(':')) return null
        return hostAndPort.substring(0, close + 1) to after.removePrefix(":")
    }

    private fun normaliseIpv6Host(bracketed: String): String? =
        Ipv6.parse(bracketed.substring(1, bracketed.length - 1))?.let { "[${Ipv6.serialise(it)}]" }

    private fun normaliseHost(host: String): String? {
        if (host.isEmpty()) return null
        val decoded = percentDecode(host)
        val ascii = try {
            IDN.toASCII(decoded, IDN.ALLOW_UNASSIGNED).lowercase()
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

    /** WHATWG percent-decode: `%XX` becomes that byte, a lone `%` stays (and is then a forbidden host char). */
    private fun percentDecode(text: String): String {
        if ('%' !in text) return text
        val bytes = java.io.ByteArrayOutputStream()
        val utf8 = text.toByteArray(Charsets.UTF_8)
        var i = 0
        while (i < utf8.size) {
            val b = utf8[i]
            val hi = if (b == '%'.code.toByte() && i + 2 < utf8.size) hexValue(utf8[i + 1]) else -1
            val lo = if (hi >= 0) hexValue(utf8[i + 2]) else -1
            if (hi >= 0 && lo >= 0) {
                bytes.write(hi * HEX_RADIX + lo)
                i += PERCENT_TRIPLET
            } else {
                bytes.write(b.toInt())
                i++
            }
        }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }

    private fun hexValue(byte: Byte): Int = when (val c = byte.toInt().toChar()) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + DIGITS
        in 'A'..'F' -> c - 'A' + DIGITS
        else -> -1
    }

    private const val DIGITS = 10

    private const val HEX_RADIX = 16
    private const val PERCENT_TRIPLET = 3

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

/** The WHATWG URL IPv6 parser and serialiser (url.spec.whatwg.org, "IPv6 parser" / "IPv6 serializer"). */
internal object Ipv6 {
    private const val PIECES = 8
    private const val MAX_HEX_DIGITS = 4
    private const val LAST_PIECE_BEFORE_IPV4 = 6
    private const val IPV4_PARTS = 4
    private const val MAX_OCTET = 255
    private const val OCTET_SHIFT = 0x100
    private const val HEX = 16
    private const val DECIMAL = 10

    /** The eight 16-bit pieces, or null when [input] is not a valid IPv6 address. */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount", "LoopWithTooManyJumpStatements")
    fun parse(input: String): IntArray? {
        val address = IntArray(PIECES)
        var pieceIndex = 0
        var compress = -1
        var p = 0
        fun c(): Char? = input.getOrNull(p)
        if (c() == ':') {
            if (input.getOrNull(1) != ':') return null
            p += 2
            pieceIndex++
            compress = pieceIndex
        }
        while (c() != null) {
            if (pieceIndex == PIECES) return null
            if (c() == ':') {
                if (compress != -1) return null
                p++
                pieceIndex++
                compress = pieceIndex
                continue
            }
            var value = 0
            var length = 0
            while (length < MAX_HEX_DIGITS && c()?.let { Character.digit(it, HEX) >= 0 } == true) {
                value = value * HEX + Character.digit(c()!!, HEX)
                p++
                length++
            }
            if (c() == '.') {
                if (length == 0) return null
                p -= length
                if (pieceIndex > LAST_PIECE_BEFORE_IPV4) return null
                var numbersSeen = 0
                while (c() != null) {
                    var ipv4Piece = -1
                    if (numbersSeen > 0) {
                        if (c() == '.' && numbersSeen < IPV4_PARTS) p++ else return null
                    }
                    if (c()?.isAsciiDigit() != true) return null
                    while (c()?.isAsciiDigit() == true) {
                        val number = c()!! - '0'
                        ipv4Piece = when (ipv4Piece) {
                            -1 -> number
                            0 -> return null
                            else -> ipv4Piece * DECIMAL + number
                        }
                        if (ipv4Piece > MAX_OCTET) return null
                        p++
                    }
                    address[pieceIndex] = address[pieceIndex] * OCTET_SHIFT + ipv4Piece
                    numbersSeen++
                    if (numbersSeen == 2 || numbersSeen == IPV4_PARTS) pieceIndex++
                }
                if (numbersSeen != IPV4_PARTS) return null
                break
            } else if (c() == ':') {
                p++
                if (c() == null) return null
            } else if (c() != null) {
                return null
            }
            address[pieceIndex] = value
            pieceIndex++
        }
        if (compress != -1) {
            var swaps = pieceIndex - compress
            pieceIndex = PIECES - 1
            while (pieceIndex != 0 && swaps > 0) {
                val other = compress + swaps - 1
                address[pieceIndex] = address[other].also { address[other] = address[pieceIndex] }
                pieceIndex--
                swaps--
            }
        } else if (pieceIndex != PIECES) {
            return null
        }
        return address
    }

    /** Lower-case hex pieces; the first longest run (2+) of zero pieces becomes `::`. */
    fun serialise(address: IntArray): String {
        var bestStart = -1
        var bestLength = 1
        var i = 0
        while (i < PIECES) {
            if (address[i] != 0) {
                i++
                continue
            }
            val start = i
            while (i < PIECES && address[i] == 0) i++
            if (i - start > bestLength) {
                bestStart = start
                bestLength = i - start
            }
        }
        return buildString {
            var index = 0
            var ignoreZero = false
            while (index < PIECES) {
                if (ignoreZero && address[index] == 0) {
                    index++
                    continue
                }
                ignoreZero = false
                if (index == bestStart) {
                    append(if (index == 0) "::" else ":")
                    ignoreZero = true
                    index++
                    continue
                }
                append(address[index].toString(HEX))
                if (index != PIECES - 1) append(':')
                index++
            }
        }
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'
}
