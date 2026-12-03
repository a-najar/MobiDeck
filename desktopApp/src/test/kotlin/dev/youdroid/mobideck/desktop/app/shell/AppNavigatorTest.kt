package dev.youdroid.mobideck.desktop.app.shell

import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class AppNavigatorTest {
    private val phone = PairedDevice("a", "Pixel", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", connected = false)

    private fun TestScope.navigator(api: FakeCompanionApi) =
        AppNavigator(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))

    @Test
    fun `landing - pairing first, the deck once a phone is paired, nothing while starting`() {
        assertNull(landingDestination(ServerStatus.Starting, 0))
        assertNull(landingDestination(ServerStatus.Stopped, 3))
        assertEquals(AppDestination.Status, landingDestination(ServerStatus.Running(7711, "id", "Mac"), 0))
        assertEquals(AppDestination.Deck, landingDestination(ServerStatus.Running(7711, "id", "Mac"), 1))
        assertEquals(AppDestination.Status, landingDestination(ServerStatus.PortInUse(7711), 0))
    }

    @Test
    fun `moves to the deck when the server answers with paired phones`() = runTest {
        val api = FakeCompanionApi()
        api.pairedDevices.value = listOf(phone)
        val nav = navigator(api)
        assertEquals(AppDestination.Status, nav.destination.value)
        api.start()
        assertEquals(AppDestination.Deck, nav.destination.value)
        // Only once: later changes never move the user.
        nav.navigate(AppDestination.Phones)
        api.stop()
        api.start()
        assertEquals(AppDestination.Phones, nav.destination.value)
    }

    @Test
    fun `a section the user picked before the server answered is kept`() = runTest {
        val api = FakeCompanionApi()
        api.pairedDevices.value = listOf(phone)
        val nav = navigator(api)
        nav.navigate(AppDestination.Settings)
        api.start()
        assertEquals(AppDestination.Settings, nav.destination.value)
    }
}
