package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import java.io.IOException
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// Port of desktop-companion/src/discovery.test.ts (the pure rules).
class DiscoveryRulesTest {
    private val identity = ServerIdentity(serverId = "srv-1", serverName = "Studio Mac")

    @Test
    fun `keeps the plain instance name first, then numbers retries`() {
        assertEquals("Studio Mac", DiscoveryRules.instanceName("Studio Mac", 1))
        assertEquals("Studio Mac (2)", DiscoveryRules.instanceName("Studio Mac", 2))
    }

    @Test
    fun `the host name is a local name of our own, derived from the server id`() {
        assertEquals("mobideck-3f2a9c1077b4.local", DiscoveryRules.mdnsHostName("3F2A9C10-77B4-4E8E-9D1A-0123456789AB"))
        assertEquals("mobideck-computer.local", DiscoveryRules.mdnsHostName("***"))
        assertEquals("mobideck-srv1.local", DiscoveryRules.mdnsHostName(identity.serverId))
        assertNotEquals(InetAddress.getLocalHost().hostName, DiscoveryRules.mdnsHostName(identity.serverId), "never claims the computer's own host name")
    }

    @Test
    fun `the service is _mobideck_tcp with the TXT keys phones read, unsuffixed on a retry`() {
        assertEquals("_mobideck._tcp.local.", DiscoveryRules.SERVICE_TYPE)
        assertEquals(mapOf("v" to "1", "id" to "srv-1", "name" to "Studio Mac"), DiscoveryRules.txtRecord(identity))
    }

    @Test
    fun `explains macOS Local Network privacy for a refused multicast send`() {
        val reason = DiscoveryRules.describeAdvertiseError(IOException("No route to host"), Platform.Mac)
        assertTrue("Privacy & Security > Local Network" in reason)
        assertTrue("Local Network" in DiscoveryRules.describeAdvertiseError(IOException("Operation not permitted"), Platform.Mac))
        assertTrue("Local Network" in DiscoveryRules.describeAdvertiseError(IOException("send EHOSTUNREACH 224.0.0.251:5353"), Platform.Mac))
    }

    @Test
    fun `passes other errors through`() {
        assertEquals("No route to host", DiscoveryRules.describeAdvertiseError(IOException("No route to host"), Platform.Windows))
        assertEquals("boom", DiscoveryRules.describeAdvertiseError(IOException("boom"), Platform.Mac))
    }

    @Test
    fun `reports each reason once`() {
        val reported = mutableListOf<String>()
        val report = ReportOncePerReason { reported += it }
        listOf("blocked", "blocked", "other", "blocked").forEach { report(it) }
        assertEquals(listOf("blocked", "other"), reported)
    }

    private fun v4(name: String, address: String, prefix: Int = 24, display: String = name, loopback: Boolean = false, noMac: Boolean = false) =
        NetworkCandidate(name, display, address, isIPv4 = true, prefixLength = prefix, isLoopback = loopback, hasNoHardwareAddress = noMac)

    private fun v6(name: String, address: String) = NetworkCandidate(name, name, address, isIPv4 = false, prefixLength = 64)

    // Android resolves to the first IPv4 only: a WSL adapter listed first made connect time out.
    @Test
    fun `drops hypervisor, container and tunnel adapters, keeping the Wi-Fi or Ethernet address`() {
        val addresses = DiscoveryRules.advertisedIPv4Addresses(
            listOf(
                v4("vEthernet (WSL)", "172.28.160.1"),
                v4("VirtualBox Host-Only Network", "192.168.56.1"),
                v4("docker0", "172.17.0.1"),
                v4("bridge100", "192.168.64.1"),
                v4("utun3", "100.101.102.103"),
                v4("Wi-Fi", "192.168.1.20"),
                v6("Wi-Fi", "fe80::1"),
                v4("lo0", "127.0.0.1", loopback = true, noMac = true),
            ),
        )
        assertEquals(listOf("192.168.1.20"), addresses.map { it.address })
    }

    @Test
    fun `matches unreachable adapters by their Windows display name too`() {
        val addresses = DiscoveryRules.advertisedIPv4Addresses(
            listOf(v4("eth5", "172.28.160.1", display = "vEthernet (WSL)"), v4("wlan0", "192.168.1.20", display = "Intel Wi-Fi 6E AX211")),
        )
        assertEquals(listOf("192.168.1.20"), addresses.map { it.address })
    }

    @Test
    fun `drops link-local addresses`() {
        assertEquals(listOf("10.0.0.5"), DiscoveryRules.advertisedIPv4Addresses(listOf(v4("en5", "169.254.10.2"), v4("en0", "10.0.0.5"))).map { it.address })
    }

    @Test
    fun `keeps every candidate rather than going silent when only odd adapters exist`() {
        assertEquals(
            listOf("172.20.0.1"),
            DiscoveryRules.advertisedIPv4Addresses(listOf(v4("vEthernet (Default Switch)", "172.20.0.1"))).map { it.address },
        )
    }

    @Test
    fun `one responder per subnet, in interface order`() {
        val targets = DiscoveryRules.respondersFor(
            listOf(v4("en0", "192.168.1.20"), v4("en7", "10.0.0.5", prefix = 8), v4("en8", "192.168.1.21"), v4("en9", "10.1.2.3", prefix = 8)),
        )
        assertEquals(listOf("192.168.1.20", "10.0.0.5"), targets.map { it.address })
        assertEquals("192.168.1.0/24", v4("en0", "192.168.1.20").subnet())
        assertEquals("10.0.0.0/8", v4("en7", "10.1.2.3", prefix = 8).subnet())
    }

    @Test
    fun `the start-up probe is a standard PTR query for our service type`() {
        val query = MdnsQuery.ptrQuery(DiscoveryRules.SERVICE_TYPE)
        val expected = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0) +
            byteArrayOf(9) + "_mobideck".toByteArray() + byteArrayOf(4) + "_tcp".toByteArray() + byteArrayOf(5) + "local".toByteArray() +
            byteArrayOf(0, 0, 12, 0, 1)
        assertEquals(expected.toList(), query.toList())
        val unicast = MdnsQuery.ptrQuery(DiscoveryRules.SERVICE_TYPE, unicastResponse = true)
        assertEquals(listOf<Byte>(0x80.toByte(), 1), unicast.takeLast(2), "QU bit set in the question class")
    }
}
