package dev.youdroid.mobideck.protocol

/**
 * PROTOCOL.md v1.4 pairing link, shown by the desktop as a QR code:
 * `mobideck://pair?v=1&host=…&port=…&id=…&name=…&code=…`.
 *
 * Untrusted input on the phone (anyone can make a QR code): [parsePairingUri] rejects the whole link
 * when any part is off. Mirrors desktop-companion `profiles/pairing-uri.ts` (build + strict parse).
 */
data class PairingUri(
    val hosts: List<String>,
    val port: Int,
    val serverId: String,
    val serverName: String,
    val code: String,
) {
    // The code is a short-lived secret: keep it out of logs and crash reports.
    override fun toString(): String = "PairingUri(hosts=$hosts, port=$port, serverId=$serverId, serverName=$serverName, code=******)"

    companion object {
        const val PREFIX = "mobideck://pair?"
        const val MAX_HOSTS = 4
        const val MAX_NAME = 64
        const val MAX_LENGTH = 2048
    }
}

private const val MAX_PORT = 65535
private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val IPV4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
private val DNS = Regex("^(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.?$")
private val ALL_DIGITS_AND_DOTS = Regex("^[0-9.]+$")
private val CODE = Regex("^[0-9]{6}$")
private val PORT = Regex("^[0-9]{1,5}$")

/** An IPv4 literal or a DNS name (not something that only looks like a malformed IP). */
fun isPairingHost(host: String): Boolean = IPV4.matches(host) || (DNS.matches(host) && !ALL_DIGITS_AND_DOTS.matches(host))

/**
 * Builds the link exactly like the reference `buildPairingUri`: at most [PairingUri.MAX_HOSTS]
 * hosts, the name cut to [PairingUri.MAX_NAME] UTF-16 units, `URLSearchParams` escaping with `%20`
 * for spaces.
 */
fun buildPairingUri(link: PairingUri): String = buildString {
    append(PairingUri.PREFIX)
    val params = buildList {
        add("v" to "1")
        link.hosts.take(PairingUri.MAX_HOSTS).forEach { add("host" to it) }
        add("port" to link.port.toString())
        add("id" to link.serverId)
        add("name" to link.serverName.take(PairingUri.MAX_NAME))
        add("code" to link.code)
    }
    params.forEachIndexed { index, (name, value) ->
        if (index > 0) append('&')
        append(formEncode(name)).append('=').append(formEncode(value))
    }
}

/** Null for anything that isn't a valid pairing link. Pure; mirrors the reference `parsePairingUri`. */
fun parsePairingUri(uri: String): PairingUri? {
    if (!uri.startsWith(PairingUri.PREFIX) || uri.length > PairingUri.MAX_LENGTH) return null
    val params = parseQuery(uri.substring(PairingUri.PREFIX.length)) ?: return null
    fun single(name: String): String? = params[name]?.singleOrNull()

    if (single("v") != "1") return null
    val hosts = params["host"].orEmpty()
    if (hosts.isEmpty() || hosts.size > PairingUri.MAX_HOSTS || !hosts.all(::isPairingHost)) return null
    val port = single("port")?.takeIf(PORT::matches)?.toInt()?.takeIf { it in 1..MAX_PORT } ?: return null
    val serverId = single("id")?.takeIf(UUID::matches) ?: return null
    val name = single("name")?.takeIf { name ->
        name.isNotBlank() && name.length <= PairingUri.MAX_NAME && name.none { it < ' ' || it == '\u007f' }
    } ?: return null
    val code = single("code")?.takeIf(CODE::matches) ?: return null
    return PairingUri(hosts, port, serverId, name, code)
}

/** WHATWG `application/x-www-form-urlencoded` serializer, with `%20` (not `+`) for a space. */
private fun formEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val b = byte.toInt() and 0xFF
        val c = b.toChar()
        if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '*' || c == '-' || c == '.' || c == '_') {
            append(c)
        } else {
            append('%').append(UPPER_HEX[b shr 4]).append(UPPER_HEX[b and 0xF])
        }
    }
}

/** `application/x-www-form-urlencoded` query → name → values (in order). Null on bad escapes. */
private fun parseQuery(query: String): Map<String, List<String>>? {
    val out = LinkedHashMap<String, MutableList<String>>()
    if (query.isEmpty()) return out
    for (pair in query.split('&')) {
        if (pair.isEmpty()) continue
        val eq = pair.indexOf('=')
        val rawName = if (eq < 0) pair else pair.substring(0, eq)
        val rawValue = if (eq < 0) "" else pair.substring(eq + 1)
        val name = formDecode(rawName) ?: return null
        val value = formDecode(rawValue) ?: return null
        out.getOrPut(name) { mutableListOf() } += value
    }
    return out
}

/**
 * Form-urlencoded decoding (`+` is a space, `%XX` runs are UTF-8 bytes), like `URLDecoder` but
 * multiplatform. Null on a truncated or non-hex escape.
 */
private fun formDecode(text: String): String? {
    if ('%' !in text && '+' !in text) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        when (val c = text[i]) {
            '+' -> { out.append(' '); i++ }
            '%' -> {
                val bytes = ArrayList<Byte>()
                while (i < text.length && text[i] == '%') {
                    if (i + 2 >= text.length) return null
                    val hi = text[i + 1].digitToIntOrNull(HEX) ?: return null
                    val lo = text[i + 2].digitToIntOrNull(HEX) ?: return null
                    bytes += (hi * HEX + lo).toByte()
                    i += ESCAPE_LENGTH
                }
                out.append(bytes.toByteArray().decodeToString())
            }
            else -> { out.append(c); i++ }
        }
    }
    return out.toString()
}

private const val HEX = 16
private const val ESCAPE_LENGTH = 3
private const val UPPER_HEX = "0123456789ABCDEF"
