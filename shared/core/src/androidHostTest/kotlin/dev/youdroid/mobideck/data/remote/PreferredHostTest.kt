package dev.youdroid.mobideck.data.remote

import java.net.Inet4Address
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Review follow-up: a computer answering with a WSL / VM address first must still be reached over the Wi-Fi one. */
class PreferredHostTest {

    private val wifi = listOf(LocalSubnet(v4("192.168.1.42"), 24))

    @Test
    fun `the address on the phone's own subnet wins over one listed first`() {
        assertEquals("192.168.1.20", preferredHost(listOf(v4("172.28.160.1"), v4("192.168.1.20")), wifi))
    }

    @Test
    fun `falls back to the first IPv4 when none is on a known subnet`() {
        assertEquals("10.0.0.5", preferredHost(listOf(InetAddress.getByName("fe80::1"), v4("10.0.0.5"), v4("10.0.0.6")), wifi))
        assertEquals("10.0.0.5", preferredHost(listOf(v4("10.0.0.5")), emptyList()))
    }

    @Test
    fun `IPv6 only resolves to nothing`() {
        assertNull(preferredHost(listOf(InetAddress.getByName("fe80::1")), wifi))
    }

    @Test
    fun `subnet matching respects the prefix length`() {
        val subnet = LocalSubnet(v4("10.1.2.3"), 16)
        assertEquals(true, subnet.contains(v4("10.1.200.9")))
        assertEquals(false, subnet.contains(v4("10.2.0.1")))
        assertEquals(true, LocalSubnet(v4("10.1.2.3"), 0).contains(v4("192.168.0.1")))
        assertEquals(false, LocalSubnet(v4("10.1.2.3"), 33).contains(v4("10.1.2.3")))
    }

    private fun v4(text: String) = InetAddress.getByName(text) as Inet4Address
}
