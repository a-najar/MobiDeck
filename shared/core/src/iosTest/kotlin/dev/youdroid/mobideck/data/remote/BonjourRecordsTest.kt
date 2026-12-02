package dev.youdroid.mobideck.data.remote

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BonjourRecordsTest {

    @Test
    fun `an ipv4 sockaddr becomes a dotted address`() {
        val sockaddrIn = byteArrayOf(16, 2, 0x1E, 0x1E, 192.toByte(), 168.toByte(), 1, 20, 0, 0, 0, 0, 0, 0, 0, 0)
        assertEquals("192.168.1.20", ipv4FromSockaddr(sockaddrIn))
    }

    @Test
    fun `ipv6 and truncated sockaddrs are skipped`() {
        val sockaddrIn6 = ByteArray(28).also { it[0] = 28; it[1] = 30 }
        assertNull(ipv4FromSockaddr(sockaddrIn6))
        assertNull(ipv4FromSockaddr(byteArrayOf(16, 2, 0)))
    }

    @Test
    fun `utf8 txt values are decoded`() {
        assertEquals("Studio Mac", txtValue("Studio Mac".encodeToByteArray()))
        assertEquals("", txtValue(ByteArray(0)))
    }

    @Test
    fun `txt values that are not utf8 are skipped`() {
        assertNull(txtValue(byteArrayOf(0xC3.toByte(), 0x28)))
    }
}
