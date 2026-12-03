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
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.app.decks.DecksActions
import dev.youdroid.mobideck.desktop.app.decks.FakeDeckFiles
import dev.youdroid.mobideck.desktop.app.decks.PickedDeckFile
import dev.youdroid.mobideck.desktop.server.profiles.ImportPreviewOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfileSummary
import dev.youdroid.mobideck.desktop.server.profiles.RiskyAction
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

    // ---- PROFILES-IMAGES: Settings › Decks ----

    private fun decksApi() = FakeProfilesApi(
        listOf(
            ProfileSummary("default", "My Deck", active = false, isDefault = true, valid = true),
            ProfileSummary("streaming", "Streaming", active = true, isDefault = false, valid = true),
            ProfileSummary("broken", "Coding", active = false, isDefault = false, valid = false, error = "columns: must be an integer 1..8"),
        ),
    )

    @Test
    fun `decks section`() = runTest {
        val decks = DecksViewModel(decksApi(), uiScope(), FakeDeckFiles())
        decks.requestDelete("streaming")
        decks.startRename("default")
        decks.editPrompt("Main deck")
        val settings = SettingsViewModel(FakeSettingsApi(), uiScope())
        val file = Screenshots.render("decks", heightDp = 1180) {
            AppFrame(AppDestination.Settings, {}) {
                SettingsScreen(settings.state.value, SettingsActions({}, {}, {}, {}), decks = { DecksSection(decks.state.value, DecksActions({})) })
            }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `decks import preview`() = runTest {
        val api = decksApi()
        api.nextPreview = ImportPreviewOutcome.Ready(
            FakeProfilesApi.preview("Shared stream deck").copy(
                pages = 2,
                keys = 9,
                images = 1,
                risky = listOf(
                    RiskyAction("pages[0].keys[3].action", RiskyAction.Kind.Shell, "osascript -e 'tell app \"OBS\" to activate'"),
                    RiskyAction("pages[1].keys[0].action.mac", RiskyAction.Kind.OpenApp, "Spotify"),
                ),
            ),
        )
        val decks = DecksViewModel(api, uiScope(), FakeDeckFiles(picked = PickedDeckFile.Read("{}")))
        decks.pickImport()
        val file = Screenshots.render("decks-import", heightDp = 1180) {
            AppFrame(AppDestination.Settings, {}) {
                ScreenFrame(title = "Settings") { DecksSection(decks.state.value, DecksActions({})) }
            }
        }
        assertTrue(file.length() > 0)
    }
}
