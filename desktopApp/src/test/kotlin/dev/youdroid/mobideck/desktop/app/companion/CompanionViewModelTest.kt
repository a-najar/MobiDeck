package dev.youdroid.mobideck.desktop.app.companion

import dev.youdroid.mobideck.desktop.server.api.KeyFailureNotice
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CompanionViewModelTest {
    private val phoneA = PairedDevice("a", "Pixel", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", connected = true)
    private val phoneB = PairedDevice("b", "", "2026-02-01T00:00:00Z", "2026-02-02T00:00:00Z", connected = false)

    private fun TestScope.viewModel(api: FakeCompanionApi) =
        CompanionViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))

    @Test
    fun `initial state reflects a stopped server`() = runTest {
        val vm = viewModel(FakeCompanionApi())
        val state = vm.state.value
        assertEquals(ServerStatus.Stopped, state.status)
        assertNull(state.pairingCode)
        assertNull(state.serverName)
        assertNull(state.problem)
        assertEquals(ServerCommand.Start, state.tray.serverToggle)
        assertEquals(emptyList(), state.devices)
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
    fun `devices are ordered newest first with a name fallback`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        api.pairedDevices.value = listOf(phoneA, phoneB)
        val rows = vm.state.value.devices
        assertEquals(listOf("b", "a"), rows.map { it.deviceId })
        assertEquals(UNNAMED_PHONE, rows[0].name)
        assertTrue(rows[1].connected)
    }

    @Test
    fun `remove needs a confirm click`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        api.pairedDevices.value = listOf(phoneA, phoneB)

        vm.requestRevoke("a")
        assertTrue(vm.state.value.devices.first { it.deviceId == "a" }.armed)
        assertEquals(emptyList(), api.revoked)

        vm.requestRevoke("a")
        assertEquals(listOf("a"), api.revoked)
        assertEquals(listOf("b"), vm.state.value.devices.map { it.deviceId })
    }

    @Test
    fun `an armed remove disarms after three seconds`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        api.pairedDevices.value = listOf(phoneA)

        vm.requestRevoke("a")
        advanceTimeBy(CompanionViewModel.REVOKE_CONFIRM_MS - 1)
        runCurrent()
        assertTrue(vm.state.value.devices.single().armed)

        advanceTimeBy(2)
        runCurrent()
        assertFalse(vm.state.value.devices.single().armed)

        vm.requestRevoke("a") // arms again, does not revoke
        assertEquals(emptyList(), api.revoked)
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
    fun `tray status line follows connections`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        vm.start()
        api.pairedDevices.value = listOf(phoneA, phoneB)
        assertEquals("Running · 1 phone connected", vm.state.value.tray.statusLine)
        assertEquals(StatusPill("1 connected", StatusTone.Ok), vm.state.value.pill)
    }

    @Test
    fun `config warnings, accessibility and key failures reach the window`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        assertNull(vm.state.value.configWarning)
        assertNull(vm.state.value.accessibilityWarning)
        assertEquals(emptyList(), vm.state.value.failures)

        api.configWarning.value = "Ignoring invalid edit to profile.json"
        api.accessibilityBlocked.value = true
        api.recentFailures.value = listOf(KeyFailureNotice("obs", "blocked", 42L, accessibilityBlocked = true))

        val state = vm.state.value
        assertEquals("Ignoring invalid edit to profile.json", state.configWarning)
        assertEquals(accessibilityWarning(true), state.accessibilityWarning)
        assertEquals(listOf(FailureRowState("obs", "blocked", 42L)), state.failures)

        api.configWarning.value = null
        assertNull(vm.state.value.configWarning)
    }
}
