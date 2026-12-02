package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity

/**
 * The pure rules of mDNS advertising. Reference: desktop-companion/src/discovery.ts (PROTOCOL.md
 * "Discovery"); every function here has a twin there and the same tests.
 */
object DiscoveryRules {
    /** DNS-SD service type phones browse (shared/core `DiscoveredDesktops`). */
    const val SERVICE_TYPE = "_mobideck._tcp.local."

    /**
     * A quick restart collides with our own previous announcement, as does a second companion on
     * the same machine; standard mDNS practice is to pick a new instance name. Phones show TXT
     * `name` and key tokens by TXT `id`, so the suffix is invisible to them.
     */
    fun instanceName(base: String, attempt: Int): String = if (attempt == 1) base else "$base ($attempt)"

    /**
     * The host label our SRV record points at (`<label>.local`), and the only name we publish A
     * records for. It must NOT be the computer's own name: answering for it alongside the OS's own
     * responder made macOS rename the Mac (`…-2.local`) on every start, and Windows host names
     * have no `.local` at all.
     */
    fun mdnsHostLabel(serverId: String): String {
        val label = serverId.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(HOST_ID_CHARS).ifEmpty { "computer" }
        return "mobideck-$label"
    }

    fun mdnsHostName(serverId: String): String = "${mdnsHostLabel(serverId)}.local"

    /** TXT keys phones read: protocol `v`, server `id` and display `name` (always unsuffixed). */
    fun txtRecord(identity: ServerIdentity): Map<String, String> =
        linkedMapOf("v" to "1", "id" to identity.serverId, "name" to identity.serverName)

    /**
     * Adapters a phone on the Wi-Fi can't reach: hypervisor / container bridges (WSL and Hyper-V
     * `vEthernet`, VirtualBox, VMware, Docker, libvirt, UTM/Parallels/Internet Sharing `bridge*`)
     * and tunnels / Apple peer links (VPNs, Tailscale, ZeroTier, AWDL). Matched on the interface
     * name and (Java on Windows names adapters `eth3`, `wlan0`…) on its display name.
     */
    private val UNREACHABLE_ADAPTER = Regex(
        "^(vethernet|virtualbox|vboxnet|vmware|vmnet|docker|br-|veth|virbr|bridge|utun|tun|tap|wg|tailscale|zt|awdl|llw|anpi|ipsec|ppp)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The IPv4 addresses to answer with for our host name. Android resolves to the first IPv4 it
     * gets: a WSL `vEthernet` 172.x address listed first made the computer show under "Nearby
     * computers" but time out on connect. Link-local (169.254.x) is dropped too. If filtering
     * leaves nothing (unusual adapter names), every candidate is kept rather than going silent.
     */
    fun advertisedIPv4Addresses(interfaces: List<NetworkCandidate>): List<NetworkCandidate> {
        val candidates = interfaces.filter { it.isIPv4 && !it.isLoopback && !it.hasNoHardwareAddress }
        val reachable = candidates.filter { candidate ->
            !UNREACHABLE_ADAPTER.containsMatchIn(candidate.interfaceName) &&
                !UNREACHABLE_ADAPTER.containsMatchIn(candidate.displayName) &&
                !candidate.address.startsWith("169.254.")
        }
        return reachable.ifEmpty { candidates }
    }

    /**
     * One responder per IPv4 subnet (fix-log F30). Replies leave through the responder's own
     * interface, so a computer on Ethernet and Wi-Fi in different subnets answers on both. Two
     * interfaces in the SAME subnet share a multicast domain: two responders there would see each
     * other's address records as a name conflict and rename, so the first one (interface order)
     * serves that subnet alone.
     */
    fun respondersFor(addresses: List<NetworkCandidate>): List<NetworkCandidate> =
        addresses.distinctBy { it.subnet() }

    /**
     * A readable reason for an mDNS send failure. "No route to host" (EHOSTUNREACH) / "Operation
     * not permitted" (EPERM) on the multicast group is how macOS's Local Network privacy blocks an
     * app that has not been allowed (yet): every packet is refused, while connecting by IP works.
     */
    fun describeAdvertiseError(error: Throwable, platform: Platform): String {
        val message = error.message ?: error::class.simpleName ?: "mDNS failed"
        if (platform == Platform.Mac && LOCAL_NETWORK_REFUSAL.containsMatchIn(message)) {
            return "macOS is blocking MobiDeck from the local network, so phones cannot find this computer. " +
                "Allow MobiDeck in System Settings > Privacy & Security > Local Network"
        }
        return message
    }

    private val LOCAL_NETWORK_REFUSAL = Regex("EHOSTUNREACH|EPERM|No route to host|Operation not permitted", RegexOption.IGNORE_CASE)
    private const val HOST_ID_CHARS = 12
}

/** One address of one network interface, as the advertiser sees it. */
data class NetworkCandidate(
    val interfaceName: String,
    val displayName: String,
    val address: String,
    val isIPv4: Boolean,
    val prefixLength: Int,
    val isLoopback: Boolean = false,
    /** No (or an all-zero) MAC: loopback and point-to-point tunnels. */
    val hasNoHardwareAddress: Boolean = false,
) {
    /** The IPv4 network this address is in, e.g. "192.168.1.0/24". */
    fun subnet(): String {
        val octets = address.split('.').mapNotNull(String::toIntOrNull)
        if (!isIPv4 || octets.size != IPV4_OCTETS) return address
        val value = octets.fold(0L) { acc, octet -> (acc shl BITS_PER_OCTET) or octet.toLong() }
        val prefix = prefixLength.coerceIn(0, IPV4_BITS)
        val mask = if (prefix == 0) 0L else (IPV4_MASK shl (IPV4_BITS - prefix)) and IPV4_MASK
        val network = value and mask
        return (IPV4_OCTETS - 1 downTo 0).joinToString(".") { ((network shr (it * BITS_PER_OCTET)) and OCTET_MASK).toString() } + "/$prefix"
    }

    private companion object {
        const val IPV4_OCTETS = 4
        const val BITS_PER_OCTET = 8
        const val IPV4_BITS = 32
        const val IPV4_MASK = 0xffffffffL
        const val OCTET_MASK = 0xffL
    }
}

/**
 * Reports each distinct reason once. A blocked network otherwise reports the same failure for
 * every announcement and every query.
 */
class ReportOncePerReason(private val report: (String) -> Unit) {
    private val seen = mutableSetOf<String>()

    @Synchronized
    operator fun invoke(reason: String) {
        if (seen.add(reason)) report(reason)
    }
}
