package dev.youdroid.mobideck.desktop.app.firewall

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.desktop.app.decks.DecksSection
import dev.youdroid.mobideck.desktop.app.decks.DecksViewModel
import dev.youdroid.mobideck.desktop.app.screens.Screenshots
import dev.youdroid.mobideck.desktop.app.settings.SettingsActions
import dev.youdroid.mobideck.desktop.app.settings.SettingsScreen
import dev.youdroid.mobideck.desktop.app.settings.SettingsViewModel
import dev.youdroid.mobideck.desktop.app.shell.AppDestination
import dev.youdroid.mobideck.desktop.app.shell.AppFrame
import dev.youdroid.mobideck.desktop.app.status.StatusActions
import dev.youdroid.mobideck.desktop.app.status.StatusScreen
import dev.youdroid.mobideck.desktop.app.status.StatusViewModel
import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryRules
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeProfilesApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeQrEncoder
import dev.youdroid.mobideck.desktop.server.fakes.FakeSettingsApi
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRule
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus
import dev.youdroid.mobideck.desktop.server.firewall.WindowsFirewall
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import dev.youdroid.mobideck.desktop.server.settings.LoginItemStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** Phase 7 WIN-PACKAGING screens: build/screens/firewall-*.png (Windows look: Accessibility is not required there). */
@OptIn(ExperimentalCoroutinesApi::class)
class FirewallScreensRenderTest {
    private val rule = FirewallRule.forChannel(ReleaseChannel.Beta, 7711, """C:\Users\me\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe""")

    private fun TestScope.uiScope() = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))

    private suspend fun TestScope.renderPrompt(name: String, state: FirewallUiState): java.io.File {
        val companion = FakeCompanionApi(serverName = "Office PC").apply {
            start()
            discovery.value = DiscoveryStatus.Failed(DiscoveryRules.WINDOWS_BLOCKED)
        }
        val status = StatusViewModel(companion, uiScope(), FakeQrEncoder())
        return Screenshots.render(name) {
            AppFrame(AppDestination.Status, {}) {
                Column(Modifier.fillMaxSize()) {
                    FirewallPromptBanner(state, FirewallActions.NONE)
                    Box(Modifier.weight(1f).fillMaxSize()) { StatusScreen(status.state.value, StatusActions({}, {}, {}, {})) }
                }
            }
        }
    }

    private fun TestScope.renderSettings(name: String, firewall: FirewallUiState): java.io.File {
        val api = FakeSettingsApi(
            DesktopSettings(remoteInputEnabled = true, startAtLogin = true, loginItem = LoginItemStatus.Enabled),
            AccessibilityState(AccessibilityGrant.NotRequired, "MobiDeck Beta"),
        )
        val settings = SettingsViewModel(api, uiScope())
        val decks = DecksViewModel(FakeProfilesApi(), uiScope())
        return Screenshots.render(name, heightDp = 860) {
            AppFrame(AppDestination.Settings, {}) {
                SettingsScreen(
                    settings.state.value, SettingsActions.of(settings), decks = { DecksSection(decks.state.value, {}) },
                    firewall = firewall, firewallActions = FirewallActions.NONE,
                )
            }
        }
    }

    @Test
    fun `first-run prompt, waiting for UAC, and its outcomes`() = runTest {
        val missing = FirewallUiState(rule = rule, status = FirewallStatus.Missing, promptVisible = true)
        assertTrue(renderPrompt("firewall-prompt", missing).length() > 0)
        assertTrue(renderPrompt("firewall-prompt-waiting", missing.copy(working = true)).length() > 0)
        val added = FirewallUiState(rule = rule, status = FirewallStatus.Allowed, bannerMessage = allowOutcome(dev.youdroid.mobideck.desktop.server.firewall.FirewallChange.Added, rule))
        assertTrue(renderPrompt("firewall-prompt-added", added).length() > 0)
        val declined = missing.copy(promptVisible = false, bannerMessage = allowOutcome(dev.youdroid.mobideck.desktop.server.firewall.FirewallChange.Declined, rule))
        assertTrue(renderPrompt("firewall-prompt-declined", declined).length() > 0)
    }

    @Test
    fun `settings row - missing, allowed, public network, failed change`() = runTest {
        val base = FirewallUiState(rule = rule)
        assertTrue(renderSettings("firewall-settings-missing", base.copy(status = FirewallStatus.Missing)).length() > 0)
        assertTrue(renderSettings("firewall-settings-allowed", base.copy(status = FirewallStatus.Allowed)).length() > 0)
        assertTrue(renderSettings("firewall-settings-public", base.copy(status = FirewallStatus.Unknown(WindowsFirewall.publicNetworkReason(rule)))).length() > 0)
        val failed = base.copy(
            status = FirewallStatus.Missing,
            settingsMessage = FirewallMessage("Could not add the firewall rule: netsh exited with 1", FirewallTone.Error),
        )
        assertTrue(renderSettings("firewall-settings-failed", failed).length() > 0)
        val removed = base.copy(
            status = FirewallStatus.Missing,
            settingsMessage = removeOutcome(dev.youdroid.mobideck.desktop.server.firewall.FirewallRemoval.Removed, rule),
        )
        assertTrue(renderSettings("firewall-settings-removed", removed).length() > 0)
    }
}
