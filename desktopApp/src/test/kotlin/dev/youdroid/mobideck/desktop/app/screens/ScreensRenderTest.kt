package dev.youdroid.mobideck.desktop.app.screens

import dev.youdroid.mobideck.desktop.app.editor.DeckEditorActions
import dev.youdroid.mobideck.desktop.app.editor.DeckEditorScreen
import dev.youdroid.mobideck.desktop.app.editor.DeckEditorViewModel
import dev.youdroid.mobideck.desktop.app.phones.PhonesScreen
import dev.youdroid.mobideck.desktop.app.phones.PhonesViewModel
import dev.youdroid.mobideck.desktop.app.settings.SettingsActions
import dev.youdroid.mobideck.desktop.app.settings.SettingsScreen
import dev.youdroid.mobideck.desktop.app.settings.SettingsViewModel
import dev.youdroid.mobideck.desktop.app.decks.DecksSection
import dev.youdroid.mobideck.desktop.app.decks.DecksViewModel
import dev.youdroid.mobideck.desktop.app.shell.AppDestination
import dev.youdroid.mobideck.desktop.app.shell.AppFrame
import dev.youdroid.mobideck.desktop.app.status.StatusActions
import dev.youdroid.mobideck.desktop.app.status.StatusScreen
import dev.youdroid.mobideck.desktop.app.status.StatusViewModel
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.KeyFailureNotice
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.catalog.StarterActionCatalog
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeImagesApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeInstalledApps
import dev.youdroid.mobideck.desktop.server.fakes.FakeProfilesApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeQrEncoder
import dev.youdroid.mobideck.desktop.server.fakes.FakeSettingsApi
import dev.youdroid.mobideck.desktop.server.pairing.qr.QrCodeEncoder
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Renders every screen with fake ports to desktopApp/build/screens/<name>.png (visual check without a
 * window). `./gradlew :desktopApp:test --tests '*ScreensRenderTest'`. Each agent adds its screens here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreensRenderTest {
    private val now = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()

    private fun TestScope.uiScope() = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))

    private suspend fun runningCompanion() = FakeCompanionApi(serverName = "Studio Mac").apply {
        start()
        discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))
        pairedDevices.value = listOf(
            PairedDevice("a", "Pixel 9", "2026-11-01T10:00:00Z", "2026-12-03T11:59:00Z", connected = true),
            PairedDevice("b", "iPhone 17", "2026-11-20T10:00:00Z", "2026-12-03T09:00:00Z", connected = false),
        )
        recentFailures.value = listOf(KeyFailureNotice("obs-scene", "OBS is not running.", now - 60_000, accessibilityBlocked = false))
    }

    @Test
    fun `status screen`() = runTest {
        val vm = StatusViewModel(runningCompanion(), uiScope(), FakeQrEncoder())
        val file = Screenshots.render("status") {
            AppFrame(AppDestination.Status, {}) { StatusScreen(vm.state.value, StatusActions({}, {}, {}, {})) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `phones screen`() = runTest {
        val vm = PhonesViewModel(runningCompanion(), uiScope())
        val file = Screenshots.render("phones") {
            AppFrame(AppDestination.Phones, {}) { PhonesScreen(vm.state.value, {}, nowMillis = { now }) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `deck editor skeleton`() = runTest {
        val vm = DeckEditorViewModel(FakeDeckEditorApi(), StarterActionCatalog(), FakeInstalledApps(), FakeImagesApi(), Platform.Mac, uiScope())
        val file = Screenshots.render("deck-editor") {
            AppFrame(AppDestination.Deck, {}) { DeckEditorScreen(vm.state.value, DeckEditorActions({}, {}, {})) }
        }
        assertTrue(file.length() > 0)
    }

    // ---- SETTINGS ------------------------------------------------------------------------------

    private fun TestScope.renderSettings(name: String, api: FakeSettingsApi, heightDp: Int = Screenshots.WINDOW_HEIGHT_DP): java.io.File {
        val settings = SettingsViewModel(api, uiScope())
        val decks = DecksViewModel(FakeProfilesApi(), uiScope())
        return Screenshots.render(name, heightDp = heightDp) {
            AppFrame(AppDestination.Settings, {}) {
                SettingsScreen(settings.state.value, SettingsActions({}, {}, {}, {}), decks = { DecksSection(decks.state.value, {}) })
            }
        }
    }

    @Test
    fun `settings - access not granted, remote input off`() = runTest {
        val api = FakeSettingsApi(accessibility = AccessibilityState(AccessibilityGrant.NotGranted, "MobiDeck Beta"))
        assertTrue(renderSettings("settings-not-granted", api, heightDp = 860).length() > 0)
    }

    @Test
    fun `settings - granted, remote input on at 1_5x, login refused`() = runTest {
        val api = FakeSettingsApi(
            DesktopSettings(remoteInputEnabled = true, pointerSpeed = 1.5, startAtLogin = false),
            AccessibilityState(AccessibilityGrant.Granted, "Terminal"),
        )
        val settings = SettingsViewModel(api, uiScope())
        api.failure = "Start at login works in the installed app, not in a development run."
        settings.setStartAtLogin(true)
        val decks = DecksViewModel(FakeProfilesApi(), uiScope())
        val file = Screenshots.render("settings-granted", heightDp = 860) {
            AppFrame(AppDestination.Settings, {}) {
                SettingsScreen(settings.state.value, SettingsActions({}, {}, {}, {}), decks = { DecksSection(decks.state.value, {}) })
            }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `status with the real pairing QR and the D3 banner`() = runTest {
        val companion = runningCompanion().apply { accessibilityBlocked.value = true }
        val access = kotlinx.coroutines.flow.MutableStateFlow(AccessibilityState(AccessibilityGrant.NotGranted, "Terminal"))
        val vm = StatusViewModel(companion, uiScope(), QrCodeEncoder, access)
        val file = Screenshots.render("status-qr") {
            AppFrame(AppDestination.Status, {}) { StatusScreen(vm.state.value, StatusActions({}, {}, {}, {})) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `settings skeleton`() = runTest {
        val settings = SettingsViewModel(FakeSettingsApi(), uiScope())
        val decks = DecksViewModel(FakeProfilesApi(), uiScope())
        val file = Screenshots.render("settings") {
            AppFrame(AppDestination.Settings, {}) {
                SettingsScreen(settings.state.value, SettingsActions({}, {}, {}, {}), decks = { DecksSection(decks.state.value, {}) })
            }
        }
        assertTrue(file.length() > 0)
    }
}
