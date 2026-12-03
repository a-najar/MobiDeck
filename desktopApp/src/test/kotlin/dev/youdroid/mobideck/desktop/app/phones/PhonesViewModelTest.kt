package dev.youdroid.mobideck.desktop.app.phones

import dev.youdroid.mobideck.desktop.app.companion.UNNAMED_PHONE
import dev.youdroid.mobideck.desktop.server.api.KeyFailureNotice
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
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
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PhonesViewModelTest {
    private val phoneA = PairedDevice("a", "Pixel", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", connected = true)
    private val phoneB = PairedDevice("b", "", "2026-02-01T00:00:00Z", "2026-02-02T00:00:00Z", connected = false)

    private fun TestScope.viewModel(api: FakeCompanionApi) =
        PhonesViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))

    @Test
    fun `devices are ordered newest first with a name fallback`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        assertEquals(emptyList(), vm.state.value.devices)
        api.pairedDevices.value = listOf(phoneA, phoneB)
        val rows = vm.state.value.devices
        assertEquals(listOf("b", "a"), rows.map { it.deviceId })
        assertEquals(UNNAMED_PHONE, rows[0].name)
        assertTrue(rows[1].connected)
        assertEquals("2 paired · 1 connected", phonesSubtitle(rows))
        assertEquals("None paired", phonesSubtitle(emptyList()))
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
        advanceTimeBy(PhonesViewModel.REVOKE_CONFIRM_MS - 1)
        runCurrent()
        assertTrue(vm.state.value.devices.single().armed)

        advanceTimeBy(2)
        runCurrent()
        assertFalse(vm.state.value.devices.single().armed)

        vm.requestRevoke("a") // arms again, does not revoke
        assertEquals(emptyList(), api.revoked)
    }

    @Test
    fun `key failures are listed newest first`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        api.recentFailures.value = listOf(KeyFailureNotice("obs", "blocked", 42L, accessibilityBlocked = true))
        assertEquals(listOf(FailureRowState("obs", "blocked", 42L)), vm.state.value.failures)
    }
}
