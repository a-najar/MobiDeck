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
            AppFrame(AppDestination.Deck, {}) { DeckEditorScreen(vm.state.value, DeckEditorActions.None) }
        }
        assertTrue(file.length() > 0)
    }

    private fun TestScope.editorViewModel() =
        DeckEditorViewModel(FakeDeckEditorApi(), StarterActionCatalog(), FakeInstalledApps(), FakeImagesApi(), Platform.Mac, uiScope())

    private fun renderEditor(name: String, vm: DeckEditorViewModel) = Screenshots.render(name) {
        AppFrame(AppDestination.Deck, {}) { DeckEditorScreen(vm.state.value, DeckEditorActions.None) }
    }

    @Test
    fun `deck editor with a key selected`() = runTest {
        val vm = editorViewModel()
        vm.apply(dev.youdroid.mobideck.desktop.server.editor.ProfileEdit.SetKeyStyle("play", glyph = "▶"))
        vm.selectKey("mute")
        assertTrue(renderEditor("deck-editor-key", vm).length() > 0)
    }

    @Test
    fun `deck editor inside a folder with an empty slot selected`() = runTest {
        val vm = editorViewModel()
        vm.moveKey("site", "tools")
        vm.openFolder("folder-tools")
        vm.selectSlot(5)
        assertTrue(renderEditor("deck-editor-folder", vm).length() > 0)
    }

    @Test
    fun `deck editor icon chooser`() = runTest {
        val vm = editorViewModel()
        vm.openIconChooser("mute")
        assertTrue(renderEditor("deck-editor-icons", vm).length() > 0)
    }

    @Test
    fun `deck editor new folder prompt`() = runTest {
        val vm = editorViewModel()
        vm.selectSlot(3)
        vm.askNewFolder()
        assertTrue(renderEditor("deck-editor-prompt", vm).length() > 0)
    }

    @Test
    fun `deck editor stand-in picker`() = runTest {
        val vm = editorViewModel()
        vm.onAddAction("main", 3)
        assertTrue(renderEditor("deck-editor-picker", vm).length() > 0)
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
