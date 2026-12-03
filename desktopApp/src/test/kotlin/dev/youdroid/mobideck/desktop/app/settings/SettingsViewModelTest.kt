package dev.youdroid.mobideck.desktop.app.settings

import dev.youdroid.mobideck.desktop.server.fakes.FakeSettingsApi
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private fun TestScope.viewModel(api: FakeSettingsApi, polls: Int = SettingsViewModel.GRANT_POLLS) =
        SettingsViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), grantPolls = polls)

    @Test
    fun `remote input and accessibility go through the api`() = runTest {
        val api = FakeSettingsApi()
        val vm = viewModel(api)
        vm.load()
        assertEquals(1, api.loads)
        vm.setRemoteInput(true)
        assertTrue(vm.state.value.settings.remoteInputEnabled)
        vm.requestAccessibility()
        assertEquals(1, api.accessibilityRequests)
        assertTrue(vm.state.value.showAccessibility)
        api.accessibility.value = AccessibilityState(AccessibilityGrant.NotRequired, "MobiDeck")
        assertFalse(vm.state.value.showAccessibility)
    }

    @Test
    fun `a failed save shows the reason until the next good one`() = runTest {
        val api = FakeSettingsApi().apply { failure = "settings.json has errors" }
        val vm = viewModel(api)
        vm.setPointerSpeed(2.0)
        assertEquals("settings.json has errors", vm.state.value.error)
        assertEquals(1.0, vm.state.value.pointerSpeed, "the stored speed again")
        api.failure = null
        vm.setPointerSpeed(2.0)
        assertNull(vm.state.value.error)
        assertEquals(2.0, vm.state.value.settings.pointerSpeed)
    }

    @Test
    fun `the released speed shows while it is being saved`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = object : FakeSettingsApi(DesktopSettings(remoteInputEnabled = true)) {
            override suspend fun setPointerSpeed(speed: Double): SettingsResult {
                gate.await()
                return super.setPointerSpeed(speed)
            }
        }
        val vm = viewModel(api)
        vm.setPointerSpeed(2.5)
        assertEquals(2.5, vm.state.value.pointerSpeed)
        assertEquals(1.0, vm.state.value.settings.pointerSpeed)
        gate.complete(Unit)
        assertNull(vm.state.value.pendingPointerSpeed)
        assertEquals(2.5, vm.state.value.pointerSpeed)
    }

    @Test
    fun `the pointer speed is usable only while remote input is on`() = runTest {
        val api = FakeSettingsApi()
        val vm = viewModel(api)
        assertFalse(vm.state.value.pointerSpeedEnabled)
        vm.setRemoteInput(true)
        assertTrue(vm.state.value.pointerSpeedEnabled)
    }

    @Test
    fun `start at login is saved and a refusal is shown`() = runTest {
        val api = FakeSettingsApi()
        val vm = viewModel(api)
        vm.setStartAtLogin(true)
        assertTrue(vm.state.value.settings.startAtLogin)
        api.failure = "Start at login works in the installed app, not in a development run."
        vm.setStartAtLogin(false)
        assertEquals("Start at login works in the installed app, not in a development run.", vm.state.value.error)
        assertTrue(vm.state.value.settings.startAtLogin)
    }

    @Test
    fun `after grant access the grant is re-checked until it is on`() = runTest {
        val api = FakeSettingsApi().apply {
            grantOnRefresh = AccessibilityGrant.Granted
            refreshesUntilGrant = 3
        }
        val vm = viewModel(api)
        assertEquals("Turn on “MobiDeck Beta” in System Settings › Privacy & Security › Accessibility, then quit and reopen MobiDeck Beta.", vm.state.value.accessibilityHelp)

        vm.requestAccessibility()
        assertTrue(vm.state.value.waitingForGrant)
        advanceTimeBy(SettingsViewModel.GRANT_POLL_MS + 1)
        assertEquals(1, api.accessibilityRefreshes)
        advanceTimeBy(2 * SettingsViewModel.GRANT_POLL_MS)
        assertEquals(3, api.accessibilityRefreshes)
        assertEquals(AccessibilityGrant.Granted, vm.state.value.accessibility.grant)
        assertFalse(vm.state.value.waitingForGrant)
        assertNull(vm.state.value.accessibilityHelp)

        advanceTimeBy(10 * SettingsViewModel.GRANT_POLL_MS)
        assertEquals(3, api.accessibilityRefreshes, "no more checks once granted")
    }

    @Test
    fun `the re-check gives up after a while`() = runTest {
        val api = FakeSettingsApi()
        val vm = viewModel(api, polls = 4)
        vm.requestAccessibility()
        advanceTimeBy(100 * SettingsViewModel.GRANT_POLL_MS)
        assertEquals(4, api.accessibilityRefreshes)
        assertFalse(vm.state.value.waitingForGrant)
        assertEquals(AccessibilityGrant.NotGranted, vm.state.value.accessibility.grant)
    }

    @Test
    fun `a granted computer is not re-checked, refresh asks once`() = runTest {
        val api = FakeSettingsApi(accessibility = AccessibilityState(AccessibilityGrant.Granted, "Terminal"))
        val vm = viewModel(api)
        vm.requestAccessibility()
        advanceTimeBy(10 * SettingsViewModel.GRANT_POLL_MS)
        assertEquals(0, api.accessibilityRefreshes)
        vm.refreshAccessibility()
        assertEquals(1, api.accessibilityRefreshes)
    }

    @Test
    fun `pointer speed rules follow the reference range input`() {
        assertEquals("1.0×", pointerSpeedLabel(1.0))
        assertEquals("0.25×", pointerSpeedLabel(0.25))
        assertEquals("1.5×", pointerSpeedLabel(1.5))
        assertEquals("4.0×", pointerSpeedLabel(4.0))
        assertEquals("2.75×", pointerSpeedLabel(2.75))
        assertEquals(0f, pointerSpeedFraction(0.25))
        assertEquals(1f, pointerSpeedFraction(4.0))
        assertEquals(1f, pointerSpeedFraction(9.0))
        assertEquals(0.25, pointerSpeedAt(0f))
        assertEquals(4.0, pointerSpeedAt(1f))
        assertEquals(1.0, pointerSpeedAt(pointerSpeedFraction(1.0)))
        assertEquals(1.0, pointerSpeedAt(pointerSpeedFraction(1.1)), "snapped to 0.25 steps")
        assertEquals(1.25, pointerSpeedAt(pointerSpeedFraction(1.2)))
        for (step in 0..15) {
            val speed = 0.25 + step * POINTER_SPEED_STEP
            assertEquals(speed, pointerSpeedAt(pointerSpeedFraction(speed)), "round trip $speed")
        }
        assertEquals(1f / 15, POINTER_SPEED_SLIDER_STEP)
    }

    @Test
    fun `every Accessibility block reported by the companion re-checks the grant`() = runTest {
        val api = FakeSettingsApi(accessibility = AccessibilityState(AccessibilityGrant.Granted, "Terminal"))
            .apply { grantOnRefresh = AccessibilityGrant.NotGranted }
        val blocks = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val vm = SettingsViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), accessibilityBlocks = blocks)
        assertNull(vm.state.value.accessibilityHelp)
        blocks.emit(Unit)
        assertEquals(1, api.accessibilityRefreshes)
        assertEquals(AccessibilityGrant.NotGranted, vm.state.value.accessibility.grant)
        assertTrue(vm.state.value.accessibilityHelp!!.contains("Terminal"))
        blocks.emit(Unit)
        assertEquals(2, api.accessibilityRefreshes, "each block, not only the first")
    }
}
