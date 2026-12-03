package dev.youdroid.mobideck.desktop.app.status

import dev.youdroid.mobideck.desktop.app.companion.ServerCommand
import dev.youdroid.mobideck.desktop.app.companion.StatusPill
import dev.youdroid.mobideck.desktop.app.companion.StatusTone
import dev.youdroid.mobideck.desktop.app.companion.accessibilityWarning
import dev.youdroid.mobideck.desktop.app.companion.pairingPauseNotice
import dev.youdroid.mobideck.desktop.app.companion.portInUseMessage
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeQrEncoder
import dev.youdroid.mobideck.desktop.server.pairing.NoQrEncoder
import dev.youdroid.mobideck.desktop.server.pairing.QrEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StatusViewModelTest {
    private val phoneA = PairedDevice("a", "Pixel", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", connected = true)
    private val phoneB = PairedDevice("b", "", "2026-02-01T00:00:00Z", "2026-02-02T00:00:00Z", connected = false)

    private fun TestScope.viewModel(api: FakeCompanionApi, qr: QrEncoder = NoQrEncoder) =
        StatusViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), qr)

    @Test
    fun `a pairing pause shows a countdown banner until it ends, and New code lifts it`() = runTest {
        val api = FakeCompanionApi()
        val base = 1_767_323_045_006L
        val vm = StatusViewModel(
            api,
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            now = { base + testScheduler.currentTime },
        )
        vm.start()
        assertNull(vm.state.value.pairingPause)
        api.pairingPausedUntil.value = base + testScheduler.currentTime + 30_000
        assertEquals(pairingPauseNotice(30_000), vm.state.value.pairingPause)
        assertTrue(vm.state.value.pairingPause!!.contains("30 s"))
        testScheduler.advanceTimeBy(10_500)
        assertTrue(vm.state.value.pairingPause!!.contains("20 s"), vm.state.value.pairingPause)
        testScheduler.advanceTimeBy(20_000)
        assertNull(vm.state.value.pairingPause, "the pause is over")

        api.pairingPausedUntil.value = base + testScheduler.currentTime + 15 * 60_000
        assertTrue(vm.state.value.pairingPause!!.contains("15 min"))
        vm.rotatePairingCode()
        assertNull(vm.state.value.pairingPause, "New code lifts it")
    }

    @Test
    fun `pause notice wording`() {
        assertNull(pairingPauseNotice(null))
        assertNull(pairingPauseNotice(0))
        assertTrue(pairingPauseNotice(1)!!.startsWith("Pairing is paused for 1 s "))
        assertTrue(pairingPauseNotice(60_000)!!.startsWith("Pairing is paused for 1 min "))
        assertTrue(pairingPauseNotice(61_000)!!.startsWith("Pairing is paused for 2 min "))
    }

    @Test
    fun `initial state reflects a stopped server`() = runTest {
        val state = viewModel(FakeCompanionApi()).state.value
        assertEquals(ServerStatus.Stopped, state.status)
        assertNull(state.pairingCode)
        assertNull(state.serverName)
        assertNull(state.problem)
        assertNull(state.pairingLink)
        assertEquals(ServerCommand.Start, state.tray.serverToggle)
    }

    @Test
    fun `start shows the server name, the grouped code and the addresses`() = runTest {
        val api = FakeCompanionApi(serverName = "Studio Mac")
        val vm = viewModel(api)
        vm.start()
        api.discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))

        val state = vm.state.value
        assertEquals(1, api.starts)
        assertEquals("Studio Mac", state.serverName)
        assertEquals("100 000", state.pairingCode)
        assertEquals(listOf("192.168.1.20:7711"), state.addresses)
        assertEquals("Show pairing code (100 000)…", state.tray.showWindowLabel)
        assertFalse(state.busy)
    }

    @Test
    fun `the pairing link and its QR follow the code and the addresses`() = runTest {
        val api = FakeCompanionApi(serverName = "Studio Mac")
        val qr = FakeQrEncoder()
        val vm = viewModel(api, qr)
        vm.start()
        assertNull(vm.state.value.pairingLink, "no LAN address yet")
        assertNull(vm.state.value.pairingQr)

        api.discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))
        val link = assertNotNull(vm.state.value.pairingLink)
        assertTrue(link.startsWith("mobideck://pair?v=1&host=192.168.1.20&port=7711&"), link)
        assertTrue(link.contains("code=100000"), link)
        assertNotNull(vm.state.value.pairingQr)

        vm.rotatePairingCode()
        assertTrue(vm.state.value.pairingLink!!.contains("code=100001"))
        assertEquals(qr.encoded.last(), vm.state.value.pairingLink)
    }

    @Test
    fun `port in use is a problem with retry`() = runTest {
        val api = FakeCompanionApi().apply { startFailure = ServerStatus.PortInUse(7711) }
        val vm = viewModel(api)
        vm.start()
        assertEquals(portInUseMessage(7711), vm.state.value.problem)
        assertNull(vm.state.value.pairingCode)

        api.startFailure = null
        vm.retry()
        assertEquals(2, api.starts)
        assertNull(vm.state.value.problem)
    }

    @Test
    fun `rotate asks the api for a new code`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        vm.start()
        vm.rotatePairingCode()
        assertEquals("100 001", vm.state.value.pairingCode)
    }

    @Test
    fun `toggleServer stops a running server and starts a stopped one`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        vm.toggleServer()
        assertTrue(vm.state.value.status is ServerStatus.Running)
        vm.toggleServer()
        assertEquals(ServerStatus.Stopped, vm.state.value.status)
        assertEquals(1, api.stops)
        assertNull(vm.state.value.pairingCode)
    }

    @Test
    fun `discovery failure while running is a warning`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        vm.start()
        api.discovery.value = DiscoveryStatus.Failed("Multicast is blocked.")
        assertTrue(vm.state.value.discoveryWarning!!.contains("Multicast is blocked."))
    }

    @Test
    fun `tray status line and pill follow connections`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        vm.start()
        api.pairedDevices.value = listOf(phoneA, phoneB)
        assertEquals("Running · 1 phone connected", vm.state.value.tray.statusLine)
        assertEquals(StatusPill("1 connected", StatusTone.Ok), vm.state.value.pill)
    }

    @Test
    fun `config warnings and accessibility reach the screen`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        assertNull(vm.state.value.configWarning)
        assertNull(vm.state.value.accessibilityWarning)

        api.configWarning.value = "Ignoring invalid edit to profile.json"
        api.accessibilityBlocked.value = true
        assertEquals("Ignoring invalid edit to profile.json", vm.state.value.configWarning)
        assertEquals(accessibilityWarning(true), vm.state.value.accessibilityWarning)

        api.configWarning.value = null
        assertNull(vm.state.value.configWarning)
    }
}
