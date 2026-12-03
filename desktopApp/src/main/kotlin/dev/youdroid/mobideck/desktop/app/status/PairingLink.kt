package dev.youdroid.mobideck.desktop.app.status

import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.protocol.PairingUri
import dev.youdroid.mobideck.protocol.buildPairingUri

/**
 * The QR code's `mobideck://pair?…` link (companion.ts `pairingUri`): the LAN IPv4 addresses (at most
 * four), the port, this computer's id and name and the current code. Null while not running, without
 * a code, or without a LAN address (the phone could not reach us anyway). Pure.
 *
 * The reference lists every LAN IPv4 address; here they come from the mDNS advertiser, which applies
 * the same LAN filter.
 */
fun pairingLink(status: ServerStatus, code: String?, discovery: DiscoveryStatus): String? {
    val running = status as? ServerStatus.Running ?: return null
    if (code == null) return null
    val hosts = (discovery as? DiscoveryStatus.Advertising)?.addresses.orEmpty().take(PairingUri.MAX_HOSTS)
    if (hosts.isEmpty()) return null
    return buildPairingUri(PairingUri(hosts, running.port, running.serverId, running.serverName, code))
}
