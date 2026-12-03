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
 * Hosts: the addresses mDNS advertises; while it does not advertise (failed, e.g. macOS Local Network
 * blocked, or still starting) [lanAddresses], this computer's own list. The reference lists every
 * non-internal IPv4 address (`lanIPv4Addresses`); both lists here come from
 * `DiscoveryRules.advertisedIPv4Addresses`, which drops VPN / virtual / link-local adapters a phone
 * cannot reach (fix-log F5) and keeps everything when that would leave nothing.
 */
fun pairingLink(status: ServerStatus, code: String?, discovery: DiscoveryStatus, lanAddresses: List<String> = emptyList()): String? {
    val running = status as? ServerStatus.Running ?: return null
    if (code == null) return null
    val hosts = pairingHosts(discovery, lanAddresses).take(PairingUri.MAX_HOSTS)
    if (hosts.isEmpty()) return null
    return buildPairingUri(PairingUri(hosts, running.port, running.serverId, running.serverName, code))
}

/** The addresses phones can use: the advertised ones, else (not advertising) [lanAddresses]. Pure. */
fun pairingHosts(discovery: DiscoveryStatus, lanAddresses: List<String>): List<String> =
    if (discovery is DiscoveryStatus.Advertising) discovery.addresses else lanAddresses
