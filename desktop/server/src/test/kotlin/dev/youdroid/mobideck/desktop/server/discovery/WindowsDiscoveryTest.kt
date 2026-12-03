package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import java.io.IOException
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Phase 7 WIN-PACKAGING: mDNS on Windows over fake edges (no socket). Java on Windows names adapters
 * `eth3` / `wlan0` and puts the adapter's description in the display name, so these candidates look
 * like what `NetworkInterface` returns there.
 */
class WindowsDiscoveryTest {
    private val identity = ServerIdentity(serverId = "3F2A9C10-77B4-4E8E-9D1A-0123456789AB", serverName = "Office PC")

    private fun nic(name: String, description: String, address: String, prefix: Int = 24) =
        NetworkCandidate(name, description, address, isIPv4 = true, prefixLength = prefix)

    private val wifi = nic("wlan1", "Intel(R) Wi-Fi 6E AX211 160MHz", "192.168.1.30")
    private val ethernet = nic("eth2", "Realtek PCIe GbE Family Controller", "10.0.0.8", prefix = 8)
    private val hotspot = nic("wlan3", "Microsoft Wi-Fi Direct Virtual Adapter #2", "192.168.137.1")
    private val virtual = listOf(
        nic("eth5", "Hyper-V Virtual Ethernet Adapter", "172.28.160.1", prefix = 20),
        nic("eth6", "Hyper-V Virtual Ethernet Adapter #2", "172.17.0.1", prefix = 16),
        nic("eth7", "VirtualBox Host-Only Ethernet Adapter", "192.168.56.1"),
        nic("eth8", "VMware Virtual Ethernet Adapter for VMnet8", "192.168.150.1"),
        nic("net4", "TAP-Windows Adapter V9", "10.8.0.2", prefix = 16),
        nic("net5", "WireGuard Tunnel", "10.6.0.2"),
        nic("net6", "Tailscale Tunnel", "100.101.102.103", prefix = 32),
        nic("eth9", "ZeroTier Virtual Port", "10.147.17.5"),
        nic("eth10", "Cisco AnyConnect Secure Mobility Client Virtual Miniport Adapter for Windows x64", "10.200.0.9"),
        nic("eth11", "PANGP Virtual Ethernet Adapter Secure", "10.201.0.9"),
        nic("eth12", "Npcap Loopback Adapter", "169.254.10.10", prefix = 16),
        nic("eth13", "Microsoft KM-TEST Loopback Adapter", "10.99.0.1"),
        nic("eth14", "vEthernet (WSL)", "172.29.0.1", prefix = 20),
    )

    @Test
    fun `Windows adapters a phone cannot reach are dropped by their description`() {
        assertEquals(listOf(wifi, ethernet, hotspot), DiscoveryRules.windowsReachable(virtual + wifi + ethernet + hotspot))
        virtual.forEach { assertEquals(emptyList(), DiscoveryRules.windowsReachable(listOf(it, wifi)) - wifi, it.displayName) }
    }

    @Test
    fun `nothing left keeps every candidate (an external Hyper-V switch carries the LAN)`() {
        val external = nic("eth5", "Hyper-V Virtual Ethernet Adapter #3", "192.168.1.40")
        assertEquals(listOf(external), DiscoveryRules.windowsReachable(listOf(external)))
    }

    @Test
    fun `the macOS rules are unchanged by the Windows list`() {
        val mac = NetworkCandidate("en0", "en0", "192.168.1.20", isIPv4 = true, prefixLength = 24)
        assertEquals(listOf(mac), DiscoveryRules.advertisedIPv4Addresses(listOf(mac)))
        assertEquals("No route to host", DiscoveryRules.describeAdvertiseError(IOException("No route to host"), Platform.Windows))
        assertEquals("Permission denied", DiscoveryRules.describeAdvertiseError(IOException("Permission denied"), Platform.Mac))
    }

    @Test
    fun `a refused send on Windows points to the firewall prompt`() {
        val refusal = IOException("An attempt was made to access a socket in a way forbidden by its access permissions")
        assertEquals(DiscoveryRules.WINDOWS_BLOCKED, DiscoveryRules.describeAdvertiseError(refusal, Platform.Windows))
        assertTrue("Settings" in DiscoveryRules.WINDOWS_BLOCKED && DiscoveryRules.WINDOWS_BLOCKED.endsWith("."))
    }

    @Test
    fun `windowsDiscovery advertises on the LAN adapters only, one responder per subnet`() = runTest {
        val opened = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val discovery = windowsDiscovery(
            logger = object : ServerLogger {
                override fun info(message: String) = Unit
                override fun warn(message: String) {
                    warnings += message
                }
                override fun error(message: String) = Unit
            },
            interfaces = { virtual + wifi + nic("wlan1", "Intel(R) Wi-Fi 6E AX211 160MHz", "192.168.1.31") + ethernet },
            responders = { address, hostLabel ->
                opened += "${address.hostAddress} $hostLabel"
                object : MdnsResponder {
                    private var name = ""
                    override fun register(spec: ServiceSpec) {
                        name = spec.instanceName
                    }
                    override fun currentName() = name
                    override fun close() = Unit
                }
            },
            probe = { _: InetAddress -> null },
            names = { emptySet() },
            scope = backgroundScope,
            blockingDispatcher = StandardTestDispatcher(testScheduler),
        )
        discovery.advertise(identity, 7711)
        runCurrent()
        assertEquals(listOf("192.168.1.30 mobideck-3f2a9c1077b4", "10.0.0.8 mobideck-3f2a9c1077b4"), opened)
        assertEquals(DiscoveryStatus.Advertising("Office PC", listOf("192.168.1.30", "10.0.0.8")), discovery.status.value)
        assertEquals(emptyList(), warnings)
    }

    @Test
    fun `a blocked multicast send on Windows is reported once, never thrown`() = runTest {
        val warnings = mutableListOf<String>()
        val discovery = windowsDiscovery(
            logger = object : ServerLogger {
                override fun info(message: String) = Unit
                override fun warn(message: String) {
                    warnings += message
                }
                override fun error(message: String) = Unit
            },
            interfaces = { listOf(wifi, ethernet) },
            responders = { _, _ ->
                object : MdnsResponder {
                    override fun register(spec: ServiceSpec) = Unit
                    override fun currentName() = "Office PC"
                    override fun close() = Unit
                }
            },
            probe = { IOException("An attempt was made to access a socket in a way forbidden by its access permissions") },
            names = { emptySet() },
            scope = backgroundScope,
            blockingDispatcher = StandardTestDispatcher(testScheduler),
        )
        discovery.advertise(identity, 7711)
        runCurrent()
        assertEquals(DiscoveryStatus.Failed(DiscoveryRules.WINDOWS_BLOCKED), assertIs<DiscoveryStatus.Failed>(discovery.status.value))
        assertEquals(listOf(DiscoveryRules.WINDOWS_BLOCKED), warnings)
    }
}
