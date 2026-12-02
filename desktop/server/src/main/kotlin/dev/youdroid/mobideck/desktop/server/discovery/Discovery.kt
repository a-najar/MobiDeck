package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import kotlinx.coroutines.flow.StateFlow

/**
 * mDNS / DNS-SD advertising of `_mobideck._tcp` so phones list this computer under "Nearby
 * computers". Reference: desktop-companion/src/discovery.ts. The JmDNS implementation
 * (DISCOVERY-ACTIONS agent) must keep its rules:
 * - TXT `v=1`, `id=<serverId>`, `name=<serverName>`; host name derived from the server id.
 * - Name conflicts are resolved by trying `Name (2)`, `Name (3)`… up to a fixed number of attempts.
 * - Only LAN IPv4 addresses are advertised (no loopback, link-local, VPN/tunnel or virtual
 *   interfaces — fix-log F5 / F30), on every such interface.
 * - A blocked multicast socket or a failed announce is reported once per reason in [status],
 *   never thrown: the server keeps working by IP / QR code without discovery.
 */
interface Discovery {
    val status: StateFlow<DiscoveryStatus>

    /** Starts (or restarts with new values) advertising. Returns once the attempt is under way. */
    suspend fun advertise(identity: ServerIdentity, port: Int)

    /** Withdraws the records (goodbye packets) and releases sockets. Idempotent. */
    suspend fun stop()
}

sealed interface DiscoveryStatus {
    data object Stopped : DiscoveryStatus

    data object Starting : DiscoveryStatus

    /** Announced as [instanceName] (may differ from the server name after conflict renaming). */
    data class Advertising(val instanceName: String, val addresses: List<String>) : DiscoveryStatus

    /** Human-readable, already platform-specific (e.g. the macOS Local Network hint). */
    data class Failed(val reason: String) : DiscoveryStatus
}
