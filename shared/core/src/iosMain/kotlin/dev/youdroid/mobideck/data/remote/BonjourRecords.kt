package dev.youdroid.mobideck.data.remote

/** `AF_INET` on Darwin. */
private const val AF_INET_DARWIN: Byte = 2

/**
 * The dotted IPv4 address of a Darwin `sockaddr` (as returned by `nw_endpoint_get_address`), or
 * null for anything else. IPv4 only: the WebSocket URL is built as `ws://host:port`, and LAN
 * companions always have one. Layout of `sockaddr_in`: len(1) family(1) port(2) addr(4).
 */
internal fun ipv4FromSockaddr(sockaddr: ByteArray): String? {
    if (sockaddr.size < 8 || sockaddr[1] != AF_INET_DARWIN) return null
    return (4..7).joinToString(".") { (sockaddr[it].toInt() and 0xFF).toString() }
}

/** One TXT record value as text, or null when it is not valid UTF-8 (such entries are skipped). */
internal fun txtValue(bytes: ByteArray): String? = try {
    bytes.decodeToString(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    null
}
