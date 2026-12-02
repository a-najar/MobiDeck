package dev.youdroid.mobideck.domain.remote


/**
 * PROTOCOL.md v1.4 pairing link, scanned from the desktop's QR code:
 * `mobideck://pair?v=1&host=…&port=…&id=…&name=…&code=…`.
 *
 * Untrusted input (anyone can make a QR code): [parsePairingLink] rejects the whole link when any
 * part is off. A parsed link is never acted on without the user confirming the desktop's name and
 * address, and the connection must be dropped (no token kept) if `welcome.serverId` ≠ [serverId].
 */
data class PairingLink(
    val hosts: List<String>,
    val port: Int,
    val serverId: String,
    val serverName: String,
    val code: String,
) {
    /** Endpoints to try, in order. */
    val endpoints: List<DesktopEndpoint>
        get() = hosts.map { DesktopEndpoint(host = it, port = port, name = serverName, serverId = serverId) }

    // The code is a short-lived secret: keep it out of logs and crash reports.
    override fun toString(): String = "PairingLink(hosts=$hosts, port=$port, serverId=$serverId, serverName=$serverName, code=******)"
}

private const val PREFIX = "mobideck://pair?"
private const val MAX_URI = 2048
private const val MAX_HOSTS = 4
private const val MAX_NAME = 64
private const val MAX_PORT = 65535
private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val IPV4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
private val DNS = Regex("^(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.?$")
private val ALL_DIGITS_AND_DOTS = Regex("^[0-9.]+$")
private val CODE = Regex("^[0-9]{6}$")
private val PORT = Regex("^[0-9]{1,5}$")

fun isPairingHost(host: String): Boolean = IPV4.matches(host) || (DNS.matches(host) && !ALL_DIGITS_AND_DOTS.matches(host))

/** Null for anything that isn't a valid pairing link. Pure; mirrors desktop `parsePairingUri`. */
fun parsePairingLink(uri: String): PairingLink? {
    if (!uri.startsWith(PREFIX) || uri.length > MAX_URI) return null
    val params = parseQuery(uri.substring(PREFIX.length)) ?: return null
    fun single(name: String): String? = params[name]?.singleOrNull()

    if (single("v") != "1") return null
    val hosts = params["host"].orEmpty()
    if (hosts.isEmpty() || hosts.size > MAX_HOSTS || !hosts.all(::isPairingHost)) return null
    val port = single("port")?.takeIf(PORT::matches)?.toInt()?.takeIf { it in 1..MAX_PORT } ?: return null
    val serverId = single("id")?.takeIf(UUID::matches) ?: return null
    val name = single("name")?.takeIf { name ->
        name.isNotBlank() && name.length <= MAX_NAME && name.none { it < ' ' || it == '\u007f' }
    } ?: return null
    val code = single("code")?.takeIf(CODE::matches) ?: return null
    return PairingLink(hosts, port, serverId, name, code)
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
        val name = decode(rawName) ?: return null
        val value = decode(rawValue) ?: return null
        out.getOrPut(name) { mutableListOf() } += value
    }
    return out
}

/**
 * Form-urlencoded decoding (`+` is a space, `%XX` runs are UTF-8 bytes), like `URLDecoder` but
 * multiplatform. Null on a truncated or non-hex escape.
 */
private fun decode(text: String): String? {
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
