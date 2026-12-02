package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import java.io.IOException
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

// JmDnsDiscovery's orchestration over fake edges: no socket is opened. The JmDNS edge itself
// (conflict renaming, goodbye packets) is checked manually with `dns-sd -B _mobideck._tcp`.
class JmDnsDiscoveryTest {
    private val identity = ServerIdentity(serverId = "3F2A9C10-77B4-4E8E-9D1A-0123456789AB", serverName = "Studio Mac")

    private class FakeResponders(private val rename: (String) -> String = { it }) : MdnsResponderFactory {
        val opened = mutableListOf<Pair<String, String>>()
        val registered = mutableListOf<Pair<String, ServiceSpec>>()
        val closed = mutableListOf<String>()
        var failOn: String? = null

        override fun open(address: InetAddress, hostLabel: String): MdnsResponder {
            val host = address.hostAddress
            if (host == failOn) throw IOException("Can't assign requested address")
            opened += host to hostLabel
            return object : MdnsResponder {
                private var name = ""

                override fun register(spec: ServiceSpec) {
                    registered += host to spec
                    name = rename(spec.instanceName)
                }

                override fun currentName(): String = name

                override fun close() {
                    closed += host
                }
            }
        }
    }

    private fun candidate(name: String, address: String, prefix: Int = 24) =
        NetworkCandidate(name, name, address, isIPv4 = true, prefixLength = prefix)

    private fun TestScope.discovery(
        responders: FakeResponders,
        interfaces: List<NetworkCandidate> = listOf(candidate("en0", "192.168.1.20")),
        probeError: Throwable? = null,
        platform: Platform = Platform.Mac,
        warnings: MutableList<String> = mutableListOf(),
        taken: Set<String> = emptySet(),
    ) = JmDnsDiscovery(
        scope = backgroundScope,
        interfaces = { interfaces },
        responders = responders,
        probe = { probeError },
        names = { taken },
        platform = platform,
        onWarning = warnings::add,
        blockingDispatcher = StandardTestDispatcher(testScheduler),
    )

    @Test
    fun `advertises the service with the TXT keys and our own host name on each LAN subnet`() = runTest {
        val responders = FakeResponders()
        val interfaces = listOf(
            candidate("vEthernet (WSL)", "172.28.160.1"),
            candidate("en0", "192.168.1.20"),
            candidate("en7", "10.0.0.5", prefix = 8),
            candidate("en8", "192.168.1.21"),
        )
        val discovery = discovery(responders, interfaces)
        discovery.advertise(identity, 7711)
        assertEquals(DiscoveryStatus.Starting, discovery.status.value)
        runCurrent()
        assertEquals(listOf("192.168.1.20" to "mobideck-3f2a9c1077b4", "10.0.0.5" to "mobideck-3f2a9c1077b4"), responders.opened)
        val spec = responders.registered.first().second
        assertEquals(ServiceSpec("Studio Mac", 7711, mapOf("v" to "1", "id" to identity.serverId, "name" to "Studio Mac")), spec)
        assertEquals(DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20", "10.0.0.5")), discovery.status.value)
    }

    @Test
    fun `reports the instance name the responder settled on after a conflict`() = runTest {
        val discovery = discovery(FakeResponders { DiscoveryRules.instanceName(it, 2) })
        discovery.advertise(identity, 7711)
        runCurrent()
        assertEquals(DiscoveryStatus.Advertising("Studio Mac (2)", listOf("192.168.1.20")), discovery.status.value)
    }

    @Test
    fun `skips instance names another companion already announces, as Name (2), Name (3)`() = runTest {
        val responders = FakeResponders()
        val discovery = discovery(responders, taken = setOf("Studio Mac", "Studio Mac (2)", "Office PC"))
        discovery.advertise(identity, 7711)
        runCurrent()
        assertEquals("Studio Mac (3)", responders.registered.single().second.instanceName)
        assertEquals(mapOf("v" to "1", "id" to identity.serverId, "name" to "Studio Mac"), responders.registered.single().second.txt, "TXT name stays unsuffixed")
    }

    @Test
    fun `gives up after ten taken names`() = runTest {
        val taken = (1..10).map { DiscoveryRules.instanceName("Studio Mac", it) }.toSet()
        val responders = FakeResponders()
        val discovery = discovery(responders, taken = taken)
        discovery.advertise(identity, 7711)
        runCurrent()
        assertEquals(DiscoveryStatus.Failed("no free mDNS name after 10 attempts"), discovery.status.value)
        assertTrue(responders.opened.isEmpty())
    }

    @Test
    fun `a refused multicast send on macOS is reported once with the Local Network hint, never thrown`() = runTest {
        val warnings = mutableListOf<String>()
        val responders = FakeResponders()
        val interfaces = listOf(candidate("en0", "192.168.1.20"), candidate("en7", "10.0.0.5", prefix = 8))
        val discovery = discovery(responders, interfaces, IOException("No route to host"), warnings = warnings)
        discovery.advertise(identity, 7711)
        runCurrent()
        val failed = assertIs<DiscoveryStatus.Failed>(discovery.status.value)
        assertTrue("Privacy & Security > Local Network" in failed.reason)
        assertEquals(1, warnings.size, "one warning per reason, not one per interface")
        assertEquals(2, responders.registered.size, "the responders still run, so allowing Local Network later works")
    }

    @Test
    fun `an interface that can't be bound is reported and the others still advertise it`() = runTest {
        val responders = FakeResponders().apply { failOn = "10.0.0.5" }
        val discovery = discovery(responders, listOf(candidate("en0", "192.168.1.20"), candidate("en7", "10.0.0.5", prefix = 8)))
        discovery.advertise(identity, 7711)
        runCurrent()
        assertEquals(DiscoveryStatus.Failed("Can't assign requested address"), discovery.status.value)
        assertEquals(listOf("192.168.1.20"), responders.registered.map { it.first })
    }

    @Test
    fun `no LAN address means a readable failure, not silence`() = runTest {
        val discovery = discovery(FakeResponders(), interfaces = emptyList())
        discovery.advertise(identity, 7711)
        runCurrent()
        assertEquals(DiscoveryStatus.Failed(JmDnsDiscovery.NO_LAN_ADDRESS), discovery.status.value)
    }

    @Test
    fun `advertising again withdraws the old records first, and stop is idempotent`() = runTest {
        val responders = FakeResponders()
        val discovery = discovery(responders)
        discovery.advertise(identity, 7711)
        runCurrent()
        discovery.advertise(identity.copy(serverName = "Renamed"), 7712)
        runCurrent()
        assertEquals(listOf("192.168.1.20"), responders.closed)
        assertEquals(DiscoveryStatus.Advertising("Renamed", listOf("192.168.1.20")), discovery.status.value)
        discovery.stop()
        discovery.stop()
        assertEquals(listOf("192.168.1.20", "192.168.1.20"), responders.closed)
        assertEquals(DiscoveryStatus.Stopped, discovery.status.value)
    }

    @Test
    fun `stop before the announce ran opens nothing`() = runTest {
        val responders = FakeResponders()
        val discovery = discovery(responders)
        discovery.advertise(identity, 7711)
        discovery.stop()
        runCurrent()
        assertTrue(responders.opened.isEmpty())
        assertEquals(DiscoveryStatus.Stopped, discovery.status.value)
    }
}
