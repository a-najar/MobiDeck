package dev.youdroid.mobideck.domain.remote

import dev.youdroid.mobideck.protocol.parsePairingUri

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

/** Null for anything that isn't a valid pairing link. Pure; the rules live in `:shared:protocol`. */
fun parsePairingLink(uri: String): PairingLink? =
    parsePairingUri(uri)?.let { PairingLink(it.hosts, it.port, it.serverId, it.serverName, it.code) }
