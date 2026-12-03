package dev.youdroid.mobideck.desktop.app.settings

import dev.youdroid.mobideck.desktop.server.fakes.FakeSettingsApi
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import dev.youdroid.mobideck.desktop.server.settings.LoginItemStatus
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

/** Phase 6: the real "Start at login" row (SMAppService states) in the Settings view model. */
@OptIn(ExperimentalCoroutinesApi::class)
class StartAtLoginTest {
    private fun TestScope.viewModel(api: FakeSettingsApi, polls: Int = 3) =
        SettingsViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), grantPollMs = 1_000, grantPolls = polls)

    private fun api(login: LoginItemStatus) = FakeSettingsApi(
        DesktopSettings(startAtLogin = login == LoginItemStatus.Enabled || login == LoginItemStatus.RequiresApproval, loginItem = login),
        AccessibilityState(AccessibilityGrant.Granted, "MobiDeck Beta"),
    )

    @Test
    fun `the toggle switches the login item`() = runTest {
        val api = api(LoginItemStatus.Disabled)
        val vm = viewModel(api)
        assertTrue(vm.state.value.startAtLoginAvailable)
        assertNull(vm.state.value.startAtLoginHelp)
        vm.setStartAtLogin(true)
        assertEquals(LoginItemStatus.Enabled, vm.state.value.loginItem)
        assertTrue(vm.state.value.settings.startAtLogin)
        vm.setStartAtLogin(false)
        assertEquals(LoginItemStatus.Disabled, vm.state.value.loginItem)
    }

    @Test
    fun `macOS waiting for approval shows how to allow it`() = runTest {
        val api = api(LoginItemStatus.Disabled).apply { loginItemOnSave = LoginItemStatus.RequiresApproval }
        val vm = viewModel(api)
        vm.setStartAtLogin(true)
        assertTrue(vm.state.value.loginNeedsApproval)
        assertTrue(vm.state.value.settings.startAtLogin, "registered: the toggle stays on")
        assertEquals(
            "macOS registered it but waits for your OK: turn on “MobiDeck Beta” in System Settings › General › Login Items › Allow in the Background.",
            vm.state.value.startAtLoginHelp,
        )
    }

    @Test
    fun `Allow in System Settings opens it and re-checks until allowed`() = runTest {
        val api = api(LoginItemStatus.RequiresApproval)
        val vm = viewModel(api)
        vm.openLoginItemSettings()
        assertEquals(1, api.loginItemSettingsOpened)
        assertTrue(vm.state.value.waitingForLoginApproval)

        advanceTimeBy(1_001)
        assertEquals(2, api.loginItemRefreshes, "one after opening, one poll")
        api.loginItemOnRefresh = LoginItemStatus.Enabled
        advanceTimeBy(1_000)
        assertEquals(LoginItemStatus.Enabled, vm.state.value.loginItem)
        assertFalse(vm.state.value.waitingForLoginApproval)
        assertFalse(vm.state.value.loginNeedsApproval)
    }

    @Test
    fun `the re-checks stop after the last poll`() = runTest {
        val api = api(LoginItemStatus.RequiresApproval)
        val vm = viewModel(api, polls = 2)
        vm.openLoginItemSettings()
        advanceTimeBy(10_000)
        assertEquals(3, api.loginItemRefreshes)
        assertFalse(vm.state.value.waitingForLoginApproval)
        assertTrue(vm.state.value.loginNeedsApproval, "still waiting for the user")
    }

    @Test
    fun `an unavailable item disables the toggle and says why`() = runTest {
        val vm = viewModel(api(LoginItemStatus.Unavailable("Start at login works in the installed app, not in a development run.")))
        assertFalse(vm.state.value.startAtLoginAvailable)
        assertEquals("Start at login works in the installed app, not in a development run.", vm.state.value.startAtLoginHelp)
    }

    @Test
    fun `showing Settings re-reads the item`() = runTest {
        val api = api(LoginItemStatus.RequiresApproval).apply { loginItemOnRefresh = LoginItemStatus.Enabled }
        val vm = viewModel(api)
        vm.refreshLoginItem()
        assertEquals(LoginItemStatus.Enabled, vm.state.value.loginItem)
    }
}
