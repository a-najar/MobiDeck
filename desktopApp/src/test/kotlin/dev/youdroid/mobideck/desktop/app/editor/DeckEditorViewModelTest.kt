package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.catalog.StarterActionCatalog
import dev.youdroid.mobideck.desktop.server.deck.ICON_NAMES
import dev.youdroid.mobideck.desktop.server.editor.AppChoice
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.KeyStyle
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeImagesApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeInstalledApps
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.images.KeyImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DeckEditorViewModelTest {
    private fun TestScope.viewModel(
        editor: FakeDeckEditorApi = FakeDeckEditorApi(),
        images: FakeImagesApi = FakeImagesApi(),
        apps: FakeInstalledApps = FakeInstalledApps(),
        host: ActionPickerHost? = null,
    ) = DeckEditorViewModel(
        editor,
        StarterActionCatalog(),
        apps,
        images,
        Platform.Mac,
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        host,
    )

    /** Records what the editor asks the full picker for. */
    private class RecordingHost : ActionPickerHost {
        val picks = mutableListOf<Triple<ActionPickTarget, String, Boolean>>()
        val steps = mutableListOf<Pair<String, KeyGesture>>()
        override fun pick(target: ActionPickTarget, keyLabel: String, isApp: Boolean) {
            picks += Triple(target, keyLabel, isApp)
        }
        override fun editSteps(keyId: String, gesture: KeyGesture) {
            steps += keyId to gesture
        }
    }

    @Test
    fun `with a picker host, add and change open the full picker instead of the stand-in`() = runTest {
        val host = RecordingHost()
        val vm = viewModel(host = host)
        assertTrue(vm.state.value.canEditSteps)
        vm.onAddAction("stream", 2)
        vm.onPickAction("site", KeyGesture.Tap)
        vm.onPickAction("play", KeyGesture.Hold)
        assertEquals(
            listOf(
                Triple(ActionPickTarget.AddKey("stream", 2), "", false),
                Triple(ActionPickTarget.KeyAction("site", KeyGesture.Tap), "Docs", false),
                Triple(ActionPickTarget.KeyAction("play", KeyGesture.Hold), "Play", false),
            ),
            host.picks,
        )
        assertNull(vm.state.value.picking)
        assertNull(vm.state.value.quickPicker)
    }

    @Test
    fun `steps go to the host, but not for a gesture the key can't have`() = runTest {
        val host = RecordingHost()
        val vm = viewModel(host = host)
        vm.editSteps("play", KeyGesture.Tap)
        vm.editSteps("folder-tools", KeyGesture.Hold)
        assertEquals(listOf("play" to KeyGesture.Tap), host.steps)
        assertEquals(NoticeTone.Warning, vm.state.value.notice?.tone)
        assertTrue(!viewModel().state.value.canEditSteps)
    }

    @Test
    fun `an edit saved by the picker selects the key and says so`() = runTest {
        val vm = viewModel()
        vm.showSaved("main", "mute", "That page was full, so the key went to Stream.")
        assertEquals("mute", vm.state.value.selectedKeyId)
        assertEquals(EditorNotice("That page was full, so the key went to Stream.", NoticeTone.Info), vm.state.value.notice)
        vm.showNotice("profile.json changed on disk", NoticeTone.Error)
        assertEquals(NoticeTone.Error, vm.state.value.notice?.tone)
    }

    private val muteAction = buildJsonObject {
        put("type", JsonPrimitive("media"))
        put("command", JsonPrimitive("mute"))
    }

    @Test
    fun `shows visible pages first and the selected page's grid`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.load()
        val state = vm.state.value
        assertEquals(1, editor.reloads)
        assertEquals("Studio", state.deckName)
        assertEquals(listOf("main", "stream", "tools"), state.pages.map { it.id })
        assertEquals(listOf("main", "stream"), state.tabs.map { it.id })
        assertEquals("main", state.selectedPageId)
        assertEquals(8, state.cells.size)
        assertEquals(KeyCell(1, "mute", "Mute", icon = "mute", background = "#1E3A5F"), state.cells[1])
        assertEquals("tools", state.cells[4].folder)
        assertEquals(KeyCell(3), state.cells[3])
        assertEquals("4 of 8 keys · 4 × 2", state.toolbar?.info)

        vm.selectPage("tools")
        assertEquals(listOf(0), vm.state.value.cells.filter { it.keyId != null }.map { it.slot })
        assertTrue(vm.state.value.cells[0].back)
    }

    @Test
    fun `an applied edit selects what it made, a refused one shows why`() = runTest {
        val vm = viewModel()
        vm.selectPage("stream")
        vm.apply(ProfileEdit.AddKey("stream", NewKey("sound-mute", "Mute", icon = "mute", action = muteAction)))
        assertEquals("stream", vm.state.value.selectedPageId)
        assertEquals("sound-mute", vm.state.value.selectedKeyId)
        assertEquals("sound-mute", vm.state.value.inspector?.keyId)

        vm.apply(ProfileEdit.AddFolder("stream", "Scenes"))
        assertEquals("scenes", vm.state.value.selectedPageId, "a new folder opens its page")
        assertTrue(vm.state.value.cells[0].back)

        vm.apply(ProfileEdit.RemovePage("main"))
        assertEquals(NoticeTone.Warning, vm.state.value.notice?.tone)
        vm.dismissNotice()
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `a conflict is reported as an error`() = runTest {
        val editor = FakeDeckEditorApi().apply { conflictNext = true }
        val vm = viewModel(editor)
        vm.apply(ProfileEdit.RenameKey("play", "Go"))
        val notice = assertNotNull(vm.state.value.notice)
        assertTrue(notice.message.contains("changed on disk"))
        assertEquals(NoticeTone.Error, notice.tone)
    }

    @Test
    fun `a missing profile is unavailable and can be reloaded`() = runTest {
        val editor = FakeDeckEditorApi(profile = null)
        val vm = viewModel(editor)
        assertNotNull(vm.state.value.unavailable)
        assertEquals(emptyList(), vm.state.value.cells)
        vm.reload()
        assertEquals(1, editor.reloads)
    }

    @Test
    fun `folders open through their key and lead back to their page`() = runTest {
        val vm = viewModel()
        vm.openFolder("folder-tools")
        val state = vm.state.value
        assertEquals("tools", state.selectedPageId)
        assertEquals("main", state.selectedTabId, "the folder's root tab stays lit")
        assertEquals(listOf("Main", "Tools"), state.folderPath)
        assertEquals(true, state.toolbar?.isFolder)
        assertEquals("folder-tools", state.toolbar?.folderKeyId)

        vm.leaveFolder()
        assertEquals("main", vm.state.value.selectedPageId)
        assertEquals(emptyList(), vm.state.value.folderPath)
    }

    @Test
    fun `the inspector describes the selected key`() = runTest {
        val vm = viewModel()
        vm.selectKey("mute")
        val inspector = assertNotNull(vm.state.value.inspector)
        assertEquals("Mute", inspector.label)
        assertEquals("Action", inspector.kind)
        assertEquals("mute", inspector.icon)
        assertTrue(inspector.iconIsCustom)
        assertEquals("#1E3A5F", inspector.background)
        assertEquals(listOf(KeyGesture.Tap), inspector.gestures.map { it.gesture })
        assertNull(inspector.gestureBlocker)
        assertTrue(inspector.canChangeTap)
        assertEquals(listOf("stream", "tools"), inspector.moveTargets.map { it.id })

        vm.selectKey("folder-tools")
        val folder = assertNotNull(vm.state.value.inspector)
        assertEquals("Opens a folder on the phone", folder.kind)
        assertTrue(folder.isNavigation)
        assertEquals("tools", folder.folderPageId)
        assertEquals(listOf("stream"), folder.moveTargets.map { it.id }, "a folder can't move into itself")
        assertNotNull(folder.gestureBlocker)

        vm.selectSlot(3)
        assertNull(vm.state.value.inspector)
        assertEquals(3, vm.state.value.selectedSlot)
        vm.selectSlot(0)
        assertNull(vm.state.value.selectedSlot, "an occupied slot is not an empty slot")
    }

    @Test
    fun `label, colour and glyph edits save once and only when changed`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.renameKey("play", "Play")
        assertEquals(emptyList(), editor.edits, "same label: nothing to save")
        vm.renameKey("play", "Go")
        vm.setColour("play", "#2F6FDB")
        vm.setColour("mute", null)
        vm.setGlyph("site", " ★ ")
        vm.setGlyph("site", "")
        assertEquals(
            listOf(
                ProfileEdit.RenameKey("play", "Go"),
                ProfileEdit.SetKeyStyle("play", background = "#2F6FDB"),
                ProfileEdit.SetKeyStyle("mute", background = KeyStyle.CLEAR),
                ProfileEdit.SetKeyStyle("site", glyph = "★"),
                ProfileEdit.SetKeyStyle("site", glyph = KeyStyle.CLEAR),
            ),
            editor.edits,
        )
        val cells = vm.state.value.cells
        assertEquals("Go", cells[0].label)
        assertEquals("#2F6FDB", cells[0].background)
        assertNull(cells[1].background)
        assertNull(cells[2].glyph)
    }

    @Test
    fun `removing a folder key removes its folder`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.removeKey("folder-tools")
        assertEquals(ProfileEdit.RemoveFolder("folder-tools"), editor.edits.single())
        assertEquals(listOf("main", "stream"), vm.state.value.pages.map { it.id })
        vm.removeKey("play")
        assertEquals(ProfileEdit.RemoveKey("play"), editor.edits.last())
        assertNull(vm.state.value.cells[0].keyId)
    }

    @Test
    fun `drag and drop moves keys, into folders too`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        val cells = vm.state.value.cells
        vm.drop("play", DropTarget("main", cells[0]))
        assertEquals(emptyList(), editor.edits, "dropped on itself")

        vm.drop("play", DropTarget("main", cells[3]))
        assertEquals(ProfileEdit.MoveKey("play", "main", 3), editor.edits.last())
        assertEquals("play", vm.state.value.cells[3].keyId)
        assertNull(vm.state.value.notice)

        vm.drop("mute", DropTarget("main", vm.state.value.cells[4]))
        assertEquals(ProfileEdit.MoveKey("mute", "tools"), editor.edits.last())
        assertEquals("main", vm.state.value.selectedPageId, "the editor stays on the page")
        assertEquals("Moved into “Tools”.", vm.state.value.notice?.message)
        assertNull(vm.state.value.cells[1].keyId)

        vm.moveKey("site", "stream")
        assertEquals("Moved to “Stream”.", vm.state.value.notice?.message)
    }

    @Test
    fun `pages are added, renamed and deleted through the prompt and toolbar`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.askNewPage()
        assertEquals("Page 3", vm.state.value.prompt?.initial)
        vm.submitPrompt("  ")
        assertEquals("Enter a name.", vm.state.value.prompt?.error)
        vm.submitPrompt("Clips")
        assertNull(vm.state.value.prompt)
        assertEquals(ProfileEdit.AddPage("Clips"), editor.edits.last())
        val newPage = vm.state.value.selectedPageId
        assertEquals("Clips", vm.state.value.pages.first { it.id == newPage }.name)

        vm.askRenamePage()
        assertEquals("Clips", vm.state.value.prompt?.initial)
        vm.submitPrompt("Clips")
        assertNull(vm.state.value.prompt, "unchanged name just closes")
        vm.askRenamePage()
        vm.submitPrompt("x".repeat(40))
        assertNotNull(vm.state.value.prompt?.error, "a refused name keeps the dialog open")
        vm.cancelPrompt()
        assertNull(vm.state.value.prompt)

        vm.deleteCurrentPage()
        assertEquals(ProfileEdit.RemovePage(newPage!!), editor.edits.last())
        assertEquals(listOf("main", "stream"), vm.state.value.tabs.map { it.id })
        assertTrue(vm.state.value.selectedPageId in setOf("main", "stream"))

        vm.selectPage("main")
        val count = editor.edits.size
        vm.deleteCurrentPage()
        assertEquals(count, editor.edits.size, "a page with keys is not deleted")
        assertEquals("Only empty pages can be deleted.", vm.state.value.notice?.message)
    }

    @Test
    fun `a folder is made on the chosen empty slot and deleted from inside`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.selectSlot(6)
        vm.askNewFolder()
        assertEquals(EditorPrompt.Kind.NewFolder("main", 6), vm.state.value.prompt?.kind)
        vm.submitPrompt("Git")
        assertEquals(ProfileEdit.AddFolder("main", "Git", 6), editor.edits.last())
        assertEquals("git", vm.state.value.selectedPageId)
        assertEquals(NoticeTone.Info, vm.state.value.notice?.tone)

        vm.deleteCurrentPage()
        assertIs<ProfileEdit.RemoveFolder>(editor.edits.last())
        assertEquals("main", vm.state.value.selectedPageId, "back to the folder's page")
        assertNull(vm.state.value.cells[6].keyId)
    }

    @Test
    fun `the icon chooser filters names and sets or clears the icon`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.openIconChooser("site")
        val chooser = assertNotNull(vm.state.value.iconChooser)
        assertEquals(ICON_NAMES, chooser.names)
        assertNull(chooser.selected)
        vm.setIconQuery("volume")
        assertEquals(listOf("volume", "volume-down", "volume-up"), vm.state.value.iconChooser?.names)
        vm.chooseIcon("star")
        assertNull(vm.state.value.iconChooser)
        assertEquals(ProfileEdit.SetIcon("site", "star"), editor.edits.last())
        assertEquals("star", vm.state.value.cells[2].icon)

        vm.openIconChooser("site")
        assertEquals("star", vm.state.value.iconChooser?.selected)
        vm.chooseIcon(null)
        assertEquals(ProfileEdit.SetIcon("site", null), editor.edits.last())
        vm.openIconChooser("mute")
        vm.chooseIcon("mute")
        assertEquals(ProfileEdit.SetIcon("site", null), editor.edits.last(), "same icon: nothing to save")
    }

    @Test
    fun `the stand-in picker adds keys and apps and changes actions`() = runTest {
        val editor = FakeDeckEditorApi()
        val apps = FakeInstalledApps()
        val vm = viewModel(editor, apps = apps)
        vm.onAddAction("stream", 2)
        val picker = assertNotNull(vm.state.value.quickPicker)
        assertEquals(ActionPickTarget.AddKey("stream", 2), vm.state.value.picking)
        assertEquals("Add to key 3", picker.title)
        assertEquals(listOf("play-pause", "mute"), picker.entries.map { it.id }, "entries with a form wait for the full picker")
        assertEquals(listOf("Safari"), picker.apps?.map { it.name })
        vm.setPickerQuery("saf")
        assertEquals(emptyList(), vm.state.value.quickPicker?.visibleEntries)
        assertEquals(1, vm.state.value.quickPicker?.visibleApps?.size)

        vm.pickEntry("mute")
        assertNull(vm.state.value.picking)
        val added = assertIs<ProfileEdit.AddKey>(editor.edits.last())
        assertEquals(2, added.slot)
        assertEquals("stream", vm.state.value.selectedPageId)
        assertEquals(added.key.idBase, vm.state.value.selectedKeyId)

        vm.onPickAction("play", KeyGesture.Tap)
        assertEquals("Change “Play”", vm.state.value.quickPicker?.title)
        vm.pickApp(InstalledApp("Safari", "/Applications/Safari.app"))
        assertEquals(ProfileEdit.SetApp("play", AppChoice("Safari", "/Applications/Safari.app")), editor.edits.last())
        assertEquals(1, apps.scans, "the app list is loaded once")

        vm.onPickAction("play", KeyGesture.Hold)
        assertEquals(emptyList(), vm.state.value.quickPicker?.apps, "hold / double-tap can't open an app here")
        vm.pickEntry("play-pause")
        assertIs<ProfileEdit.SetGestureAction>(editor.edits.last())
        assertEquals(listOf(KeyGesture.Tap, KeyGesture.Hold), vm.state.value.inspector?.gestures?.map { it.gesture })
        vm.clearGesture("play", KeyGesture.Hold)
        assertEquals(ProfileEdit.ClearGestureAction("play", KeyGesture.Hold), editor.edits.last())
    }

    @Test
    fun `navigation keys can't get actions`() = runTest {
        val vm = viewModel()
        vm.onPickAction("folder-tools", KeyGesture.Hold)
        assertNull(vm.state.value.picking)
        assertEquals(NoticeTone.Warning, vm.state.value.notice?.tone)
    }

    @Test
    fun `a picker's result is saved through applyPicked`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.onPickAction("mute", KeyGesture.Double)
        vm.applyPicked(ActionPickTarget.KeyAction("mute", KeyGesture.Double), PickResult.Action(muteAction))
        assertEquals(ProfileEdit.SetGestureAction("mute", KeyGesture.Double, muteAction), editor.edits.last())
        assertNull(vm.state.value.picking)

        vm.applyPicked(ActionPickTarget.KeyAction("mute", KeyGesture.Hold), PickResult.App(AppChoice("Safari", "/Applications/Safari.app")))
        assertEquals(NoticeTone.Warning, vm.state.value.notice?.tone)
    }

    @Test
    fun `key pictures load for the page on screen`() = runTest {
        val picture = KeyImage("app:/Applications/Safari.app", byteArrayOf(1, 2, 3), 1, 1)
        val images = FakeImagesApi(images = mapOf(picture.sourceId to picture))
        val vm = viewModel(images = images)
        assertEquals(emptyList(), images.loaded, "the sample's keys have no pictures")
        vm.apply(ProfileEdit.AddApp("main", AppChoice("Safari", "/Applications/Safari.app"), 3))
        assertEquals(listOf<ImageSource>(ImageSource.App("/Applications/Safari.app")), images.loaded)
        assertEquals(picture, vm.state.value.cells[3].image)

        vm.selectPage("stream")
        vm.selectPage("main")
        assertEquals(1, images.loaded.size, "loaded once")

        vm.openIconChooser(vm.state.value.cells[3].keyId!!)
        vm.chooseIcon("star")
        assertNull(vm.state.value.cells[3].image, "a chosen icon replaces the picture")
    }

    // ---- review fixes ----

    @Test
    fun `review - an edit made while another is saving is queued, not dropped`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val fake = FakeDeckEditorApi()
        val slow = object : dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi by fake {
            override suspend fun apply(edit: ProfileEdit, guard: dev.youdroid.mobideck.desktop.server.editor.EditGuard?) =
                gate.await().let { fake.apply(edit, guard) }
        }
        val vm = DeckEditorViewModel(
            slow, StarterActionCatalog(), FakeInstalledApps(), FakeImagesApi(), Platform.Mac,
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )
        vm.renameKey("play", "Zoom") // Enter in the label field…
        vm.setColour("play", "#B91C1C") // …then a swatch click at once
        assertTrue(vm.state.value.busy)
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("RenameKey", "SetKeyStyle"), fake.edits.map { it::class.simpleName })
        val key = (fake.deck.value as dev.youdroid.mobideck.desktop.server.editor.DeckDocument.Ready).config.findKey("play")!!
        assertEquals("Zoom", key.label)
        assertEquals("#B91C1C", key.background)
        assertEquals(false, vm.state.value.busy)
    }

    @Test
    fun `review - a picture that failed is retried after the deck changes, and a deck switch reloads them all`() = runTest {
        val picture = KeyImage("app:/Applications/Safari.app", byteArrayOf(1, 2, 3), 1, 1)
        val images = FakeImagesApi() // Safari's icon can't be read yet
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor = editor, images = images)
        vm.apply(ProfileEdit.AddApp("main", AppChoice("Safari", "/Applications/Safari.app"), 3))
        assertEquals(1, images.loaded.size)
        assertNull(vm.state.value.cells[3].image)

        images.images = mapOf(picture.sourceId to picture) // e.g. the app was installed meanwhile
        vm.renameKey("play", "Go")
        assertEquals(2, images.loaded.size, "retried after the next change")
        assertEquals(picture, vm.state.value.cells[3].image)
        vm.renameKey("play", "Again")
        assertEquals(2, images.loaded.size, "a loaded picture is not fetched again")

        val switched = (editor.deck.value as dev.youdroid.mobideck.desktop.server.editor.DeckDocument.Ready).profile
        editor.replace(switched, deckId = "copy")
        assertEquals(3, images.loaded.size, "another deck: pictures are read again")
    }
}
