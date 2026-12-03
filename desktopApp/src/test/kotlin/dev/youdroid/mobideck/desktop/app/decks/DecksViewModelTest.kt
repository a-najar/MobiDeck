package dev.youdroid.mobideck.desktop.app.decks

import dev.youdroid.mobideck.desktop.server.fakes.FakeProfilesApi
import dev.youdroid.mobideck.desktop.server.profiles.ProfileSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class DecksViewModelTest {
    @Test
    fun `select switches the active deck, an unknown one shows why`() = runTest {
        val api = FakeProfilesApi(
            listOf(
                ProfileSummary("default", "Default", active = true, isDefault = true, valid = true),
                ProfileSummary("stream", "Stream", active = false, isDefault = false, valid = true),
            ),
        )
        val vm = DecksViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        vm.select("stream")
        assertEquals("stream", vm.state.value.profiles.active)
        assertEquals(listOf("stream"), api.selected)
        vm.select("gone")
        assertEquals("That deck no longer exists.", vm.state.value.error)
    }
}
