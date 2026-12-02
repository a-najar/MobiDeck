package dev.youdroid.mobideck.desktop.app.companion

import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Cases ported from desktop-companion/app/model.test.ts, plus the renderer's pill / time rules. */
class CompanionFormatTest {
    private val running = ServerStatus.Running(7711, "id", "Studio Mac")

    private fun devices(vararg connected: Boolean) = connected.mapIndexed { i, c ->
        PairedDevice("d$i", "P$i", pairedAt = "", lastSeenAt = "", connected = c)
    }

    @Test
    fun `statusLine counts connected phones`() {
        assertEquals("Running · no phones connected", statusLine(running, devices()))
        assertEquals("Running · 1 phone connected", statusLine(running, devices(true, false)))
        assertEquals("Running · 3 phones connected", statusLine(running, devices(true, true, true)))
    }

    @Test
    fun `statusLine explains why it is not running`() {
        assertEquals("Starting…", statusLine(ServerStatus.Starting, devices()))
        assertEquals("Not running · port 7712 is in use", statusLine(ServerStatus.PortInUse(7712), devices()))
        assertTrue("profile.json" in statusLine(ServerStatus.ConfigError("bad"), devices()))
        assertTrue("error" in statusLine(ServerStatus.Failed("boom"), devices()))
        assertEquals("Not running · stopped", statusLine(ServerStatus.Stopped, devices()))
    }

    @Test
    fun `formats the pairing code and the port-in-use message`() {
        assertEquals("123 456", formatPairingCode("123456"))
        assertEquals("––– –––", formatPairingCode(null))
        assertEquals(NO_PAIRING_CODE, formatPairingCode("12345"))
        assertTrue(Regex("Port 7710 is already in use.*command-line").containsMatchIn(portInUseMessage(7710)))
    }

    @Test
    fun `problemMessage only while not running for a reason`() {
        assertEquals(portInUseMessage(7711), problemMessage(ServerStatus.PortInUse(7711)))
        assertEquals("profile.json: keys[0] has no id", problemMessage(ServerStatus.ConfigError("profile.json: keys[0] has no id")))
        assertEquals("boom", problemMessage(ServerStatus.Failed("boom")))
        assertNull(problemMessage(running))
        assertNull(problemMessage(ServerStatus.Starting))
        assertNull(problemMessage(ServerStatus.Stopped))
    }

    @Test
    fun `statusPill mirrors the renderer`() {
        assertEquals(StatusPill("Starting…", StatusTone.Neutral), statusPill(ServerStatus.Starting, devices()))
        assertEquals(StatusPill("Running", StatusTone.Ok), statusPill(running, devices(false)))
        assertEquals(StatusPill("2 connected", StatusTone.Ok), statusPill(running, devices(true, true)))
        assertEquals(StatusPill("Not running", StatusTone.Bad), statusPill(ServerStatus.PortInUse(1), devices()))
        assertEquals(StatusPill("Not running", StatusTone.Bad), statusPill(ServerStatus.Failed("x"), devices()))
        assertEquals(StatusPill("Stopped", StatusTone.Neutral), statusPill(ServerStatus.Stopped, devices()))
    }

    @Test
    fun `timeAgo buckets`() {
        val now = Instant.parse("2026-03-10T12:00:00Z").toEpochMilli()
        fun ago(iso: String) = timeAgo(iso, now, ZoneOffset.UTC, Locale.US)
        assertEquals("just now", ago("2026-03-10T11:59:30Z"))
        assertEquals("just now", ago("2026-03-10T12:05:00Z")) // clock skew: never negative
        assertEquals("5 min ago", ago("2026-03-10T11:55:00Z"))
        assertEquals("3 h ago", ago("2026-03-10T09:00:00Z"))
        assertEquals("Mar 8, 2026", ago("2026-03-08T12:00:00Z"))
        assertEquals("", ago("not a date"))
        assertEquals("", ago(""))
    }

    @Test
    fun `device subtitle and name fallbacks`() {
        val now = Instant.parse("2026-03-10T12:00:00Z").toEpochMilli()
        assertEquals("Connected", deviceSubtitle(true, "", now))
        assertEquals("Last seen 2 min ago", deviceSubtitle(false, "2026-03-10T11:58:00Z", now, ZoneOffset.UTC, Locale.US))
        assertEquals("Last seen", deviceSubtitle(false, "garbage", now))
        assertEquals(UNNAMED_PHONE, displayName(""))
        assertEquals(UNNAMED_PHONE, displayName("   "))
        assertEquals("Pixel 9", displayName("Pixel 9"))
    }

    @Test
    fun `devices are ordered newest pairing first, unparseable last, ties stable`() {
        fun d(id: String, pairedAt: String) = PairedDevice(id, id, pairedAt, "", connected = false)
        val ordered = orderDevices(
            listOf(
                d("old", "2026-01-01T00:00:00Z"),
                d("bad", "?"),
                d("new", "2026-03-01T00:00:00Z"),
                d("tieA", "2026-02-01T00:00:00Z"),
                d("tieB", "2026-02-01T00:00:00Z"),
            ),
        )
        assertEquals(listOf("new", "tieA", "tieB", "old", "bad"), ordered.map { it.deviceId })
    }

    @Test
    fun `addresses and discovery warnings only while running`() {
        val advertising = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20", "10.0.0.5"))
        assertEquals(listOf("192.168.1.20:7711", "10.0.0.5:7711"), reachableAddresses(running, advertising))
        assertEquals(emptyList(), reachableAddresses(ServerStatus.Stopped, advertising))
        assertEquals(emptyList(), reachableAddresses(running, DiscoveryStatus.Starting))

        assertNull(discoveryWarning(running, advertising))
        assertEquals(NO_LAN_ADDRESS, discoveryWarning(running, DiscoveryStatus.Advertising("x", emptyList())))
        assertTrue("Local Network" in discoveryWarning(running, DiscoveryStatus.Failed("Allow Local Network access."))!!)
        assertNull(discoveryWarning(ServerStatus.Stopped, DiscoveryStatus.Failed("x")))
        assertNull(discoveryWarning(running, DiscoveryStatus.Starting))
    }

    @Test
    fun `tray menu`() {
        val up = trayMenu(running, "123456", devices(true))
        assertEquals("Running · 1 phone connected", up.statusLine)
        assertEquals("Show pairing code (123 456)…", up.showWindowLabel)
        assertEquals(ServerCommand.Stop, up.serverToggle)
        assertEquals("Stop server", up.serverToggleLabel)

        val down = trayMenu(ServerStatus.PortInUse(7711), null, devices())
        assertEquals("Show MobiDeck…", down.showWindowLabel)
        assertEquals(ServerCommand.Start, down.serverToggle)
        assertEquals("Start server", down.serverToggleLabel)

        assertEquals(ServerCommand.Stop, trayMenu(ServerStatus.Starting, null, devices()).serverToggle)
    }
}
