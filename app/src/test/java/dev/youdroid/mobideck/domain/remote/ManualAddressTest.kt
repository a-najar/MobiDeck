package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManualAddressTest {

    @Test
    fun `bare IPv4 uses the default companion port`() {
        assertEquals(DesktopEndpoint("192.168.1.20", 7710, "192.168.1.20:7710"), parseManualAddress("192.168.1.20"))
    }

    @Test
    fun `explicit port and surrounding whitespace are accepted`() {
        val endpoint = parseManualAddress("  10.0.0.5:9000 ")
        assertEquals("10.0.0.5", endpoint?.host)
        assertEquals(9000, endpoint?.port)
    }

    @Test
    fun `mDNS host names are accepted`() {
        assertEquals("studio-mac.local", parseManualAddress("studio-mac.local")?.host)
    }

    @Test
    fun `rejects empty, schemes, bad ports and junk`() {
        listOf("", "   ", "ws://10.0.0.5", "10.0.0.5:0", "10.0.0.5:70000", "10.0.0.5:abc", "a b", "-bad.local", "10.0.0.5:")
            .forEach { assertNull("expected '$it' to be rejected", parseManualAddress(it)) }
    }
}
