@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.youdroid.mobideck.data.remote

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSNetService
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.posix.memcpy

/** `AF_INET` on Darwin. */
private const val AF_INET_DARWIN: Byte = 2

/**
 * The dotted IPv4 address of a Darwin `sockaddr` (as in `NSNetService.addresses`), or null for
 * anything else. IPv4 only: the WebSocket URL is built as `ws://host:port`, and LAN companions
 * always have one. Layout of `sockaddr_in`: len(1) family(1) port(2) addr(4).
 */
internal fun ipv4FromSockaddr(sockaddr: ByteArray): String? {
    if (sockaddr.size < 8 || sockaddr[1] != AF_INET_DARWIN) return null
    return (4..7).joinToString(".") { (sockaddr[it].toInt() and 0xFF).toString() }
}

internal fun ipv4FromSockaddr(sockaddr: NSData): String? = ipv4FromSockaddr(sockaddr.toByteArray())

/** The TXT record as text values; entries that are not UTF-8 are skipped. */
@Suppress("DEPRECATION")
internal fun txtRecord(data: NSData?): Map<String, String> {
    if (data == null) return emptyMap()
    return NSNetService.dictionaryFromTXTRecordData(data).entries.mapNotNull { (key, value) ->
        val text = (value as? NSData)?.let { NSString.create(data = it, encoding = NSUTF8StringEncoding)?.toString() }
        if (key is String && text != null) key to text else null
    }.toMap()
}

private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val bytes = ByteArray(size)
    if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    return bytes
}
