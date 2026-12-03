package dev.youdroid.mobideck.desktop.app.settings

import dev.youdroid.mobideck.desktop.server.fakes.FakeSettingsApi
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private fun TestScope.viewModel(api: FakeSettingsApi) =
        SettingsViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))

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
        api.failure = null
        vm.setPointerSpeed(2.0)
        assertNull(vm.state.value.error)
        assertEquals(2.0, vm.state.value.settings.pointerSpeed)
    }
}
