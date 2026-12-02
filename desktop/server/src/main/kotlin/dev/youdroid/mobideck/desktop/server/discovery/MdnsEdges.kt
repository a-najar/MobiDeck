package dev.youdroid.mobideck.desktop.server.discovery

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.StandardSocketOptions
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

// The OS edges of mDNS advertising, each behind a small port so JmDnsDiscovery's rules are
// tested without a network: the interface list, a start-up multicast probe and the responder.

/** This computer's interface addresses. */
fun interface NetworkInterfaceSource {
    fun candidates(): List<NetworkCandidate>
}

/** [NetworkInterface] (up, non-virtual interfaces), in the OS's order. */
object SystemNetworkInterfaces : NetworkInterfaceSource {
    override fun candidates(): List<NetworkCandidate> = try {
        NetworkInterface.networkInterfaces().toList()
            .filter { it.isUp && !it.isVirtual }
            .flatMap { networkInterface ->
                val mac = networkInterface.hardwareAddress
                val noMac = mac == null || mac.all { it.toInt() == 0 }
                networkInterface.interfaceAddresses.map { interfaceAddress ->
                    val address = interfaceAddress.address
                    NetworkCandidate(
                        interfaceName = networkInterface.name,
                        displayName = networkInterface.displayName.orEmpty(),
                        address = address.hostAddress.substringBefore('%'),
                        isIPv4 = address is Inet4Address,
                        prefixLength = interfaceAddress.networkPrefixLength.toInt(),
                        isLoopback = address.isLoopbackAddress || networkInterface.isLoopback,
                        hasNoHardwareAddress = noMac,
                    )
                }
            }
    } catch (_: IOException) {
        emptyList()
    }
}

/**
 * Sends one query for our own service type right away, so a refused multicast send is reported at
 * start-up (JmDNS, like bonjour-service, only logs send errors of its probes and announcements).
 * Returns the send error, or null when the packet left.
 */
fun interface MulticastProbe {
    fun probe(address: InetAddress): Throwable?
}

object SocketMulticastProbe : MulticastProbe {
    private val MDNS_GROUP = InetSocketAddress("224.0.0.251", 5353)
    private const val TTL = 255

    override fun probe(address: InetAddress): Throwable? = try {
        MulticastSocket(0).use { socket ->
            NetworkInterface.getByInetAddress(address)?.let { socket.setOption(StandardSocketOptions.IP_MULTICAST_IF, it) }
            socket.timeToLive = TTL
            val query = MdnsQuery.ptrQuery(DiscoveryRules.SERVICE_TYPE)
            socket.send(DatagramPacket(query, query.size, MDNS_GROUP))
        }
        null
    } catch (error: IOException) {
        error
    }
}

/** DNS message encoding for the probe. PURE. */
object MdnsQuery {
    private const val TYPE_PTR = 12
    private const val CLASS_IN = 1
    private const val UNICAST_RESPONSE_BIT = 0x8000
    private const val MAX_LABEL = 63

    /** A one-question standard query (id 0, no flags) for [name] PTR IN; [unicastResponse] sets the QU bit. */
    fun ptrQuery(name: String, unicastResponse: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        // Header: id 0, flags 0, 1 question, 0 answers / authority / additional.
        listOf(0, 0, 1, 0, 0, 0).forEach { out.writeShort(it) }
        name.trimEnd('.').split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..MAX_LABEL) { "bad DNS label \"$label\"" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.writeShort(TYPE_PTR)
        out.writeShort(if (unicastResponse) CLASS_IN or UNICAST_RESPONSE_BIT else CLASS_IN)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeShort(value: Int) {
        write((value shr 8) and 0xff)
        write(value and 0xff)
    }
}

/** What one responder publishes. */
data class ServiceSpec(val instanceName: String, val port: Int, val txt: Map<String, String>)

/** One mDNS responder bound to one interface address. */
interface MdnsResponder {
    /** Probes and announces [spec]. */
    fun register(spec: ServiceSpec)

    /** The instance name in use: JmDNS renames to `Name (2)`… on a conflict it sees while probing. */
    fun currentName(): String

    /** Goodbye packets for everything registered, then releases the sockets. */
    fun close()
}

fun interface MdnsResponderFactory {
    /** A responder answering only for [address], under the host name `<hostLabel>.local`. */
    fun open(address: InetAddress, hostLabel: String): MdnsResponder
}

/**
 * JmDNS: one instance per interface address. A JmDNS bound to an IPv4 address publishes only that
 * A record (no AAAA — IPv6 stays off, as both phones connect over IPv4) and sends through that
 * interface. JmDNS resolves service-name conflicts itself with the reference's `Name (2)` scheme.
 */
object JmDnsResponderFactory : MdnsResponderFactory {
    override fun open(address: InetAddress, hostLabel: String): MdnsResponder = JmDnsResponder(JmDNS.create(address, hostLabel))

    private class JmDnsResponder(private val jmdns: JmDNS) : MdnsResponder {
        @Volatile private var info: ServiceInfo? = null

        override fun register(spec: ServiceSpec) {
            val created = ServiceInfo.create(DiscoveryRules.SERVICE_TYPE, spec.instanceName, spec.port, 0, 0, spec.txt)
            info = created
            jmdns.registerService(created)
        }

        override fun currentName(): String = info?.name.orEmpty()

        override fun close() {
            jmdns.unregisterAllServices()
            jmdns.close()
        }
    }
}
