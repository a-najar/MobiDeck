package dev.youdroid.mobideck.desktop.app.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.youdroid.mobideck.desktop.app.actions.ActionPicker
import dev.youdroid.mobideck.desktop.app.actions.ActionPickerActions
import dev.youdroid.mobideck.desktop.app.actions.GesturesPanel
import dev.youdroid.mobideck.desktop.app.actions.KeyActions
import dev.youdroid.mobideck.desktop.app.actions.MultiStepActions
import dev.youdroid.mobideck.desktop.app.actions.MultiStepEditor
import dev.youdroid.mobideck.desktop.app.actions.PathChooser
import dev.youdroid.mobideck.desktop.app.actions.PickerTab
import dev.youdroid.mobideck.desktop.app.actions.ShortcutRecorder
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
import dev.youdroid.mobideck.desktop.server.catalog.ActionParams
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.StarterActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.StepRequest
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.fakes.FakeAppCatalog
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
import kotlinx.coroutines.flow.map
import dev.youdroid.mobideck.desktop.app.relay.TransfersActions
import dev.youdroid.mobideck.desktop.app.relay.TransfersScreen
import dev.youdroid.mobideck.desktop.app.relay.TransfersViewModel
import dev.youdroid.mobideck.desktop.server.fakes.FakeRelayApi
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedFilePicker
import dev.youdroid.mobideck.desktop.server.relay.PeerView
import dev.youdroid.mobideck.desktop.server.relay.TransferDirection
import dev.youdroid.mobideck.desktop.server.relay.TransferState
import dev.youdroid.mobideck.desktop.server.relay.TransferView
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import dev.youdroid.mobideck.desktop.app.webcam.TestJpegs
import dev.youdroid.mobideck.desktop.app.webcam.WebcamActions
import dev.youdroid.mobideck.desktop.app.webcam.WebcamCard
import dev.youdroid.mobideck.desktop.app.webcam.WebcamIntent
import dev.youdroid.mobideck.desktop.app.webcam.WebcamViewModel
import dev.youdroid.mobideck.desktop.app.webcam.WebcamWindowContent
import dev.youdroid.mobideck.desktop.app.webcam.WebcamWindowState
import dev.youdroid.mobideck.desktop.app.webcam.decodeJpeg
import dev.youdroid.mobideck.desktop.server.camera.CameraDemand
import dev.youdroid.mobideck.desktop.server.camera.CameraFacing
import dev.youdroid.mobideck.desktop.server.camera.CameraSource
import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeWebcamApi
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
    fun `status screen while pairing is paused`() = runTest {
        val companion = runningCompanion().apply { pairingPausedUntil.value = now + 4 * 60_000 }
        val vm = StatusViewModel(companion, uiScope(), FakeQrEncoder(), now = { now })
        val file = Screenshots.render("status-pairing-paused") {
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

    // ---- ACTIONS: the picker and the steps editor, docked beside the deck editor ----

    private fun TestScope.keyActions(editor: FakeDeckEditorApi = FakeDeckEditorApi()) =
        KeyActions(editor, ReferenceActionCatalog(), FakeAppCatalog(), Platform.Mac, uiScope(), PathChooser { null })

    @Composable
    private fun BesideEditor(editor: FakeDeckEditorApi, panel: @Composable () -> Unit) {
        AppFrame(AppDestination.Deck, {}) {
            Row {
                Box(Modifier.weight(1f)) {
                    DeckEditorScreen(
                        DeckEditorViewModel(editor, StarterActionCatalog(), FakeInstalledApps(), FakeImagesApi(), Platform.Mac, CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).state.value,
                        DeckEditorActions.None,
                    )
                }
                Box(Modifier.width(400.dp).fillMaxHeight()) { panel() }
            }
        }
    }

    @Test
    fun `action picker - actions tab`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        actions.pickForNewKey("stream")
        val file = Screenshots.render("action-picker", widthDp = 1100, heightDp = 720) {
            BesideEditor(editor) { ActionPicker(actions.picker.state.value, ActionPickerActions.NONE) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `action picker - live keys and toggles`() = runTest {
        // KEYSTATE-LIVE: the live / toggle choices, found by typing "live" in the Actions tab.
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        actions.pickForNewKey("stream")
        actions.picker.selectTab(PickerTab.Actions)
        actions.picker.setActionQuery("live")
        val file = Screenshots.render("action-picker-live", widthDp = 1100, heightDp = 720) {
            BesideEditor(editor) { ActionPicker(actions.picker.state.value, ActionPickerActions.NONE) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `action picker - apps tab`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        actions.pickForKey("site", "Docs", isApp = true)
        val file = Screenshots.render("action-picker-apps", widthDp = 1100, heightDp = 720) {
            BesideEditor(editor) { ActionPicker(actions.picker.state.value, ActionPickerActions.NONE) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `action picker - shortcut form`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        actions.pickForNewKey("stream")
        actions.picker.chooseEntry("shortcut")
        actions.picker.recordKey(ShortcutRecorder.KeyPress("Digit4", meta = true, shift = true))
        val file = Screenshots.render("action-picker-form", widthDp = 1100, heightDp = 720) {
            BesideEditor(editor) { ActionPicker(actions.picker.state.value, ActionPickerActions.NONE) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `action picker - shell form`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        actions.pickForNewKey("stream")
        actions.picker.chooseEntry("shell-command")
        actions.picker.setCommand("obs-cli scene switch Live")
        val file = Screenshots.render("action-picker-shell", widthDp = 1100, heightDp = 720) {
            BesideEditor(editor) { ActionPicker(actions.picker.state.value, ActionPickerActions.NONE) }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `multi-step editor`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        actions.steps.openForKey("play", KeyGesture.Tap)
        actions.steps.addPause()
        actions.steps.addStep(StepRequest.Entry("mute", ActionParams()))
        actions.steps.addStep(StepRequest.App("/Applications/Spotify.app"))
        val file = Screenshots.render("multi-step-editor", widthDp = 1100, heightDp = 720) {
            BesideEditor(editor) {
                MultiStepEditor(actions.steps.state.value.editor!!, MultiStepActions.NONE)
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
    fun `hold and double-tap panel`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        actions.onPickAction("play", "Play", KeyGesture.Hold)
        actions.picker.chooseEntry("mute")
        actions.picker.submit()
        actions.openGestures("play")
        val file = Screenshots.render("gestures-panel", widthDp = 1100, heightDp = 720) {
            BesideEditor(editor) { GesturesPanel(actions.steps.state.value.gestures!!, MultiStepActions.NONE) }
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

    // ---- Integration: the Deck section as the app wires it (editor + docked picker / steps editor) ----

    @Test
    fun `deck workspace - inspector with steps and the picker docked`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        val vm = DeckEditorViewModel(
            editor, ReferenceActionCatalog(), FakeAppCatalog(), FakeImagesApi(), Platform.Mac, uiScope(),
            dev.youdroid.mobideck.desktop.app.shell.KeyActionsPickerHost(actions),
        )
        vm.selectKey("play")
        vm.onPickAction("play", KeyGesture.Hold)
        val file = Screenshots.render("deck-workspace-picker") {
            AppFrame(AppDestination.Deck, {}) {
                dev.youdroid.mobideck.desktop.app.shell.DeckWorkspace(
                    vm.state.value, DeckEditorActions.None,
                    actions.picker.state.value, ActionPickerActions.NONE,
                    actions.steps.state.value, MultiStepActions.NONE,
                )
            }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `deck workspace - steps editor docked`() = runTest {
        val editor = FakeDeckEditorApi()
        val actions = keyActions(editor)
        val vm = DeckEditorViewModel(
            editor, ReferenceActionCatalog(), FakeAppCatalog(), FakeImagesApi(), Platform.Mac, uiScope(),
            dev.youdroid.mobideck.desktop.app.shell.KeyActionsPickerHost(actions),
        )
        vm.selectKey("mute")
        vm.editSteps("mute", KeyGesture.Tap)
        actions.steps.addPause()
        val file = Screenshots.render("deck-workspace-steps") {
            AppFrame(AppDestination.Deck, {}) {
                dev.youdroid.mobideck.desktop.app.shell.DeckWorkspace(
                    vm.state.value, DeckEditorActions.None,
                    actions.picker.state.value, ActionPickerActions.NONE,
                    actions.steps.state.value, MultiStepActions.NONE,
                )
            }
        }
        assertTrue(file.length() > 0)
    }

    // ---- SECURITY (D9) ----

    @Test
    fun `deck editor - invalid profile json offers Open profile json`() = runTest {
        val editor = FakeDeckEditorApi()
        editor.deck.value = dev.youdroid.mobideck.desktop.server.editor.DeckDocument.Unavailable(
            "profile.json has errors; fix them first:\n- pages[0].keys[2].slot: must be below 8",
            java.nio.file.Paths.get("/Users/me/.mobideck/profile.json"),
        )
        val vm = DeckEditorViewModel(editor, StarterActionCatalog(), FakeInstalledApps(), FakeImagesApi(), Platform.Mac, uiScope())
        assertTrue(renderEditor("deck-editor-error", vm).length() > 0)
    }

    // ---- REMOTE-INPUT --------------------------------------------------------------------------

    @Test
    fun `remote input - macOS refused the events, the grant is re-checked, both screens say so`() = runTest {
        val api = FakeSettingsApi(
            DesktopSettings(remoteInputEnabled = true, pointerSpeed = 2.0),
            AccessibilityState(AccessibilityGrant.Granted, "Terminal"),
        ).apply { grantOnRefresh = AccessibilityGrant.NotGranted }
        val blocks = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val settings = SettingsViewModel(api, uiScope(), accessibilityBlocks = blocks)
        val companion = runningCompanion().apply { accessibilityBlocked.value = true }
        val status = StatusViewModel(companion, uiScope(), QrCodeEncoder, api.accessibility)
        blocks.emit(Unit) // the input helper answered "ax": the grant was switched off meanwhile
        assertTrue(settings.state.value.accessibilityHelp != null)
        val decks = DecksViewModel(FakeProfilesApi(), uiScope())
        val settingsFile = Screenshots.render("remote-input-blocked-settings", heightDp = 860) {
            AppFrame(AppDestination.Settings, {}) {
                SettingsScreen(settings.state.value, SettingsActions({}, {}, {}, {}), decks = { DecksSection(decks.state.value, {}) })
            }
        }
        val statusFile = Screenshots.render("remote-input-blocked-status") {
            AppFrame(AppDestination.Status, {}) { StatusScreen(status.state.value, StatusActions({}, {}, {}, {})) }
        }
        assertTrue(settingsFile.length() > 0 && statusFile.length() > 0)
    }

    // ---- STRIP-FOLLOW --------------------------------------------------------------------------

    private fun stripPreview(app: dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo?, config: dev.youdroid.mobideck.desktop.server.strip.StripConfig, watching: Boolean = true) =
        dev.youdroid.mobideck.desktop.server.strip.composeStrip(
            dev.youdroid.mobideck.desktop.server.strip.ComposeInput(
                config, Platform.Mac, app,
                sliders = mapOf(
                    dev.youdroid.mobideck.desktop.server.strip.SliderId.Brightness to dev.youdroid.mobideck.desktop.server.strip.SliderState(0.7, 0.01),
                    dev.youdroid.mobideck.desktop.server.strip.SliderId.Volume to dev.youdroid.mobideck.desktop.server.strip.SliderState(0.35, 0.01),
                ),
            ),
        ).let { dev.youdroid.mobideck.desktop.server.strip.StripPreview(it.message, it.source, watching) }

    private fun TestScope.renderStrip(name: String, preview: dev.youdroid.mobideck.desktop.server.strip.StripPreview, editor: FakeDeckEditorApi = FakeDeckEditorApi()): java.io.File {
        val vm = dev.youdroid.mobideck.desktop.app.strip.StripViewModel(
            dev.youdroid.mobideck.desktop.server.fakes.FakeStripApi(preview), editor, uiScope(), io = UnconfinedTestDispatcher(testScheduler),
        )
        return Screenshots.render(name, heightDp = 900) {
            AppFrame(AppDestination.Strip, {}) {
                dev.youdroid.mobideck.desktop.app.strip.StripScreen(vm.state.value, dev.youdroid.mobideck.desktop.app.strip.StripActions())
            }
        }
    }

    @Test
    fun `touch strip - Safari in front, built-in buttons`() = runTest {
        val preview = stripPreview(dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo("Safari", "com.apple.Safari"), dev.youdroid.mobideck.desktop.server.strip.StripConfig.DEFAULT)
        assertTrue(renderStrip("strip", preview).length() > 0)
    }

    @Test
    fun `touch strip - messages scrubber, custom controls`() = runTest {
        val editor = FakeDeckEditorApi()
        editor.apply(dev.youdroid.mobideck.desktop.server.editor.ProfileEdit.SetStrip(escape = false, controls = listOf("volume", "next", "playPause")))
        val config = dev.youdroid.mobideck.desktop.server.strip.StripConfig.DEFAULT.copy(
            escape = false,
            controls = listOf(
                dev.youdroid.mobideck.desktop.server.strip.ControlId.Volume,
                dev.youdroid.mobideck.desktop.server.strip.ControlId.Next,
                dev.youdroid.mobideck.desktop.server.strip.ControlId.PlayPause,
            ),
        )
        val preview = stripPreview(dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo("Messages", "com.apple.MobileSMS"), config, watching = false)
        assertTrue(renderStrip("strip-custom", preview, editor).length() > 0)
    }

    @Test
    fun `touch strip - off`() = runTest {
        val editor = FakeDeckEditorApi()
        editor.apply(dev.youdroid.mobideck.desktop.server.editor.ProfileEdit.SetStrip(enabled = false))
        val preview = stripPreview(null, dev.youdroid.mobideck.desktop.server.strip.StripConfig.DEFAULT.copy(enabled = false), watching = false)
        assertTrue(renderStrip("strip-off", preview, editor).length() > 0)
    }

    private fun TestScope.renderFollow(name: String, configure: suspend (dev.youdroid.mobideck.desktop.app.editor.FollowPanelViewModel, FakeDeckEditorApi) -> Unit): java.io.File {
        val editor = FakeDeckEditorApi()
        val vm = DeckEditorViewModel(editor, StarterActionCatalog(), FakeInstalledApps(), FakeImagesApi(), Platform.Mac, uiScope())
        vm.selectPage("stream")
        val apps = FakeInstalledApps(
            listOf(
                dev.youdroid.mobideck.desktop.server.apps.InstalledApp("OBS", "/Applications/OBS.app"),
                dev.youdroid.mobideck.desktop.server.apps.InstalledApp("Safari", "/Applications/Safari.app"),
                dev.youdroid.mobideck.desktop.server.apps.InstalledApp("Slack", "/Applications/Slack.app"),
            ),
        )
        val follow = dev.youdroid.mobideck.desktop.app.editor.FollowPanelViewModel(editor, apps, vm.state.map { it.selectedPageId }, uiScope())
        kotlinx.coroutines.runBlocking { configure(follow, editor) }
        return Screenshots.render(name) {
            AppFrame(AppDestination.Deck, {}) {
                DeckEditorScreen(vm.state.value, DeckEditorActions.None, follow = {
                    dev.youdroid.mobideck.desktop.app.editor.FollowPanel(follow.state.value, dev.youdroid.mobideck.desktop.app.editor.FollowActions())
                })
            }
        }
    }

    @Test
    fun `deck editor - follow panel collapsed`() = runTest {
        val file = renderFollow("deck-editor-follow") { follow, _ ->
            follow.addApp("OBS")
            follow.addApp("Streamlabs")
            follow.dismissNotice()
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `deck editor - follow panel expanded`() = runTest {
        val file = renderFollow("deck-editor-follow-open") { follow, _ ->
            follow.addApp("OBS")
            follow.setDefaultPage("main")
            follow.toggleExpanded()
            follow.setDraft("s")
        }
        assertTrue(file.length() > 0)
    }

    // ---- RELAY-ENDPOINT: clipboard and files between computers ----

    private fun relayTransfer(
        id: String,
        direction: TransferDirection,
        purpose: XferPurpose,
        name: String,
        files: Int,
        total: Long,
        done: Long,
        state: TransferState,
        status: String,
        peer: String = "Gaming PC",
    ) = TransferView(
        id, direction, purpose, PeerView("b0000000-0000-4000-8000-00000000000b", peer),
        name, files, total, done, state, status, canReveal = state == TransferState.Done, startedAtMillis = now,
    )

    @Test
    fun `transfers - sending and receiving`() = runTest {
        val send = TransferDirection.Send
        val receive = TransferDirection.Receive
        val files = XferPurpose.Files
        val clip = XferPurpose.Clipboard
        val api = FakeRelayApi(
            peers = listOf(
                PeerView("b0000000-0000-4000-8000-00000000000b", "Gaming PC"),
                PeerView("c0000000-0000-4000-8000-00000000000c", "Studio Laptop"),
            ),
            transfers = listOf(
                relayTransfer("t1", send, files, "Holiday (3 files)", 3, 4_400_000, 1_650_000, TransferState.Active, "Sending"),
                relayTransfer("t2", receive, files, "report.pdf", 1, 820_000, 820_000, TransferState.Done, "Saved to Downloads/MobiDeck", peer = "MacBook Pro"),
                relayTransfer("t3", receive, clip, "Clipboard (text)", 1, 120, 120, TransferState.Done, "Copied: paste with ⌘V", peer = "MacBook Pro"),
                relayTransfer("t4", send, files, "video.mov", 1, 52_000_000, 9_000_000, TransferState.Paused, "Paused: waiting for the phone"),
                relayTransfer("t5", send, files, "notes.txt", 1, 2_000, 0, TransferState.Failed, "Receiving is turned off on the other computer"),
            ),
        )
        val vm = TransfersViewModel(
            api, ScriptedFilePicker(), Platform.Mac, uiScope(),
        )
        val file = Screenshots.render("transfers", heightDp = 1180) {
            AppFrame(AppDestination.Transfers, {}) {
                TransfersScreen(vm.state.value, TransfersActions())
            }
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `transfers - no other computer yet`() = runTest {
        val api = FakeRelayApi(
            receive = RelaySettings(receiveFiles = true, receiveClipboard = false),
        )
        val vm = TransfersViewModel(api, ScriptedFilePicker(), Platform.Mac, uiScope())
        val file = Screenshots.render("transfers-empty") {
            AppFrame(AppDestination.Transfers, {}) {
                TransfersScreen(vm.state.value, TransfersActions())
            }
        }
        assertTrue(file.length() > 0)
    }

    // ---- WEBCAM-UI (phase 5): the Status screen's Webcam card and the "MobiDeck Webcam" window ----

    private val webcamUrl = "http://127.0.0.1:7720/webcam"

    private suspend fun TestScope.renderStatusWithWebcam(
        name: String,
        status: CameraStatus?,
        heightDp: Int = 1100,
        intents: List<WebcamIntent> = emptyList(),
    ): java.io.File {
        val companion = FakeCompanionApi(serverName = "Studio Mac").apply {
            start()
            discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))
        }
        val vm = StatusViewModel(companion, uiScope(), FakeQrEncoder())
        val webcam = WebcamViewModel(FakeWebcamApi(status), copyText = { true }, scope = uiScope())
        intents.forEach(webcam::onIntent)
        return Screenshots.render(name, heightDp = heightDp) {
            AppFrame(AppDestination.Status, {}) {
                StatusScreen(vm.state.value, StatusActions({}, {}, {}, {})) { WebcamCard(webcam.state.value, WebcamActions()) }
            }
        }
    }

    @Test
    fun `webcam card - none without a camera`() = runTest {
        assertTrue(renderStatusWithWebcam("webcam-card-none", status = null, heightDp = Screenshots.WINDOW_HEIGHT_DP).length() > 0)
    }

    @Test
    fun `webcam card - extension off`() = runTest {
        assertTrue(renderStatusWithWebcam("webcam-card-extension-off", CameraStatus()).length() > 0)
    }

    @Test
    fun `webcam card - idle with the OBS stream, how-to open, URL copied`() = runTest {
        val status = CameraStatus(extensionConnected = true, streamUrl = webcamUrl)
        val file = renderStatusWithWebcam("webcam-card-idle", status, heightDp = 1250, intents = listOf(WebcamIntent.ToggleHowTo, WebcamIntent.CopyUrl))
        assertTrue(file.length() > 0)
    }

    @Test
    fun `webcam card - waiting for the phone`() = runTest {
        val status = CameraStatus(
            extensionConnected = true, extensionWants = true, demand = CameraDemand.LOCAL,
            windowOpen = true, streamViewers = 1, streamUrl = webcamUrl,
        )
        assertTrue(renderStatusWithWebcam("webcam-card-waiting", status).length() > 0)
    }

    @Test
    fun `webcam card - streaming`() = runTest {
        val status = CameraStatus(
            extensionConnected = true, extensionWants = true, demand = CameraDemand.LOCAL,
            windowOpen = true, streamViewers = 2, streamUrl = webcamUrl,
            streaming = CameraSource("Pixel 9", CameraFacing.Front), fps = 29,
        )
        assertTrue(renderStatusWithWebcam("webcam-card-streaming", status).length() > 0)
    }

    @Test
    fun `webcam window - waiting for the phone`() = runTest {
        val file = Screenshots.render("webcam-window-waiting", widthDp = 640, heightDp = 360) { WebcamWindowContent(WebcamWindowState()) }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `webcam window - camera off`() = runTest {
        val vm = WebcamViewModel(FakeWebcamApi(null), copyText = { true }, scope = uiScope())
        val file = Screenshots.render("webcam-window-off", widthDp = 640, heightDp = 360) { WebcamWindowContent(vm.window.value) }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `webcam window - a portrait frame letterboxed on black`() = runTest {
        val frame = checkNotNull(decodeJpeg(TestJpegs.card(360, 640)))
        val file = Screenshots.render("webcam-window-frame", widthDp = 640, heightDp = 360) {
            WebcamWindowContent(WebcamWindowState(frame, waiting = null))
        }
        assertTrue(file.length() > 0)
    }

    @Test
    fun `webcam window - a 4 by 3 frame in a 16 by 9 window`() = runTest {
        val frame = checkNotNull(decodeJpeg(TestJpegs.card(640, 480)))
        val file = Screenshots.render("webcam-window-frame-4x3", widthDp = 640, heightDp = 360) {
            WebcamWindowContent(WebcamWindowState(frame, waiting = null))
        }
        assertTrue(file.length() > 0)
    }
}
