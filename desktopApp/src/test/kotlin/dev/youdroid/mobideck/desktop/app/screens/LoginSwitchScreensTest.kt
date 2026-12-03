package dev.youdroid.mobideck.desktop.app.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.desktop.app.decks.DecksSection
import dev.youdroid.mobideck.desktop.app.decks.DecksViewModel
import dev.youdroid.mobideck.desktop.app.migration.MigrationNoteBanner
import dev.youdroid.mobideck.desktop.app.migration.MigrationNoteViewModel
import dev.youdroid.mobideck.desktop.app.settings.SettingsActions
import dev.youdroid.mobideck.desktop.app.settings.SettingsScreen
import dev.youdroid.mobideck.desktop.app.settings.SettingsViewModel
import dev.youdroid.mobideck.desktop.app.shell.AppDestination
import dev.youdroid.mobideck.desktop.app.shell.AppFrame
import dev.youdroid.mobideck.desktop.app.status.StatusActions
import dev.youdroid.mobideck.desktop.app.status.StatusScreen
import dev.youdroid.mobideck.desktop.app.status.StatusViewModel
import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeMigrationNotes
import dev.youdroid.mobideck.desktop.server.fakes.FakeProfilesApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeQrEncoder
import dev.youdroid.mobideck.desktop.server.fakes.FakeSettingsApi
import dev.youdroid.mobideck.desktop.server.migration.MigrationNote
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

/** Phase 6 LOGIN-SWITCH screens: build/screens/login-*.png and migration-note-*.png. */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginSwitchScreensTest {
    private fun TestScope.uiScope() = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))

    private fun TestScope.renderSettings(name: String, login: LoginItemStatus, waiting: Boolean = false): java.io.File {
        val api = FakeSettingsApi(
            DesktopSettings(remoteInputEnabled = false, startAtLogin = login == LoginItemStatus.Enabled || login == LoginItemStatus.RequiresApproval, loginItem = login),
            AccessibilityState(AccessibilityGrant.Granted, "MobiDeck Beta"),
        )
        val settings = SettingsViewModel(api, uiScope())
        if (waiting) settings.openLoginItemSettings()
        val decks = DecksViewModel(FakeProfilesApi(), uiScope())
        return Screenshots.render(name, heightDp = 860) {
            AppFrame(AppDestination.Settings, {}) {
                SettingsScreen(settings.state.value, SettingsActions.of(settings), decks = { DecksSection(decks.state.value, {}) })
            }
        }
    }

    @Test
    fun `settings - login item enabled`() = runTest {
        assertTrue(renderSettings("login-enabled", LoginItemStatus.Enabled).length() > 0)
    }

    @Test
    fun `settings - login item waiting for approval`() = runTest {
        assertTrue(renderSettings("login-requires-approval", LoginItemStatus.RequiresApproval).length() > 0)
        assertTrue(renderSettings("login-requires-approval-checking", LoginItemStatus.RequiresApproval, waiting = true).length() > 0)
    }

    @Test
    fun `settings - login item unavailable in a development run`() = runTest {
        val file = renderSettings("login-unavailable", LoginItemStatus.Unavailable("Start at login works in the installed app, not in a development run."))
        assertTrue(file.length() > 0)
    }

    private suspend fun TestScope.renderNote(name: String, channel: ReleaseChannel): java.io.File {
        val note = MigrationNoteViewModel(FakeMigrationNotes(MigrationNote(2, 3, "/Users/me/.mobideck")), channel, uiScope(), userHome = "/Users/me")
        note.load()
        val companion = FakeCompanionApi(serverName = "Studio Mac").apply {
            start()
            discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))
        }
        val status = StatusViewModel(companion, uiScope(), FakeQrEncoder())
        return Screenshots.render(name) {
            AppFrame(AppDestination.Status, {}) {
                Column(Modifier.fillMaxSize()) {
                    MigrationNoteBanner(note.state.value, onDismiss = {})
                    Box(Modifier.weight(1f).fillMaxSize()) { StatusScreen(status.state.value, StatusActions({}, {}, {}, {})) }
                }
            }
        }
    }

    @Test
    fun `first-run migration note - beta and stable`() = runTest {
        assertTrue(renderNote("migration-note-beta", ReleaseChannel.Beta).length() > 0)
        assertTrue(renderNote("migration-note-stable", ReleaseChannel.Stable).length() > 0)
    }
}
