package dev.youdroid.mobideck.desktop.app.status

import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.protocol.parsePairingUri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PairingLinkTest {
    private val running = ServerStatus.Running(7711, "0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d", "Studio Mac")
    private val lan = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20", "10.0.0.5", "10.0.0.6", "10.0.0.7", "10.0.0.8"))

    @Test
    fun `the link round-trips through the phone's parser with at most four hosts`() {
        val link = pairingLink(running, "123456", lan)!!
        val parsed = parsePairingUri(link)!!
        assertEquals(listOf("192.168.1.20", "10.0.0.5", "10.0.0.6", "10.0.0.7"), parsed.hosts)
        assertEquals(7711, parsed.port)
        assertEquals("Studio Mac", parsed.serverName)
        assertEquals("123456", parsed.code)
    }

    @Test
    fun `no link while stopped, without a code or without a LAN address`() {
        assertNull(pairingLink(ServerStatus.Stopped, "123456", lan))
        assertNull(pairingLink(running, null, lan))
        assertNull(pairingLink(running, "123456", DiscoveryStatus.Advertising("Studio Mac", emptyList())))
        assertNull(pairingLink(running, "123456", DiscoveryStatus.Failed("blocked")))
    }
}
