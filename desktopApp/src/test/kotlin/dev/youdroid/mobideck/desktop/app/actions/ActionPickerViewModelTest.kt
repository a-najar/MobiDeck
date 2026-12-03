package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.PickedPath
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.StepRequest
import dev.youdroid.mobideck.desktop.server.editor.AppChoice
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeAppCatalog
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ActionPickerViewModelTest {
    private class Harness(
        val editor: FakeDeckEditorApi,
        val apps: FakeAppCatalog,
        val vm: ActionPickerViewModel,
        val events: MutableList<KeyActionsEvent>,
        val steps: MutableList<StepRequest>,
        val newSteps: MutableList<Pair<String, Int?>>,
    )

    private fun TestScope.harness(
        editor: FakeDeckEditorApi = FakeDeckEditorApi(),
        platform: Platform = Platform.Mac,
        picked: PickedPath? = PickedPath("/Users/me/Projects", isDirectory = true),
        stepAnswer: String? = null,
    ): Harness {
        val apps = FakeAppCatalog()
        val events = mutableListOf<KeyActionsEvent>()
        val steps = mutableListOf<StepRequest>()
        val newSteps = mutableListOf<Pair<String, Int?>>()
        val vm = ActionPickerViewModel(
            editor = editor,
            catalog = ReferenceActionCatalog(),
            apps = apps,
            platform = platform,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            pathChooser = PathChooser { picked },
            steps = StepSink { request -> stepAnswer ?: null.also { steps += request } },
            openNewSteps = { page, slot -> newSteps += page to slot },
            onEvent = { events += it },
        )
        return Harness(editor, apps, vm, events, steps, newSteps)
    }

    private fun action(edit: ProfileEdit): JsonObject = when (edit) {
        is ProfileEdit.AddKey -> assertNotNull(edit.key.action)
        is ProfileEdit.ReplaceAction -> assertNotNull(edit.key.action)
        is ProfileEdit.SetGestureAction -> edit.action
        else -> error("no action in $edit")
    }.let { (it["mac"] as? JsonObject) ?: it }

    @Test
    fun `opens on the apps tab, scans once and filters by name`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("main"), PickerTab.Apps)
        val state = h.vm.state.value
        assertTrue(state.open)
        assertEquals("Add a key", state.title)
        assertEquals("Add", state.submitLabel)
        assertEquals(3, state.shownApps.size)
        assertEquals("3 apps", state.appsStatus)

        h.vm.setAppQuery("SPOT")
        assertEquals(listOf("Spotify"), h.vm.state.value.shownApps.map { it.name })
        h.vm.setAppQuery("zzz")
        assertEquals("No apps match.", h.vm.state.value.appsStatus)

        h.vm.close()
        h.vm.open(PickTarget.AddKey("main"), PickerTab.Apps)
        assertEquals(1, h.apps.scans, "the list is kept between openings")
        h.vm.refreshApps()
        assertEquals(1, h.apps.refreshes)
    }

    @Test
    fun `a failed scan says so and shows no apps`() = runTest {
        val h = harness()
        h.apps.failNext = true
        h.vm.open(PickTarget.AddKey("main"), PickerTab.Apps)
        assertTrue(h.vm.state.value.error!!.contains("installed apps"))
        assertTrue(h.vm.state.value.shownApps.isEmpty())
    }

    @Test
    fun `adding an app key saves the scanned app`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Apps)
        h.vm.chooseApp(h.vm.state.value.shownApps.first { it.name == "Spotify" })
        assertEquals(ProfileEdit.AddApp("stream", AppChoice("Spotify", "/Applications/Spotify.app"), null), h.editor.edits.single())
        assertFalse(h.vm.state.value.open)
        val saved = assertIs<KeyActionsEvent.Saved>(h.events.single())
        assertEquals("stream", saved.pageId)
        assertNull(saved.message)
    }

    @Test
    fun `changing a key to an app keeps the key`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.Change("site", "Docs"), PickerTab.Apps)
        assertEquals("Change “Docs”", h.vm.state.value.title)
        assertEquals("Save", h.vm.state.value.submitLabel)
        h.vm.chooseApp(h.vm.state.value.shownApps.first())
        assertEquals(ProfileEdit.SetApp("site", AppChoice("Safari", "/Applications/Safari.app")), h.editor.edits.single())
    }

    @Test
    fun `a plain action is built by the catalogue from its id`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        h.vm.chooseEntry("play-pause")
        val form = assertNotNull(h.vm.state.value.form)
        assertEquals("Play/Pause", form.label)
        h.vm.submit()
        val edit = assertIs<ProfileEdit.AddKey>(h.editor.edits.single())
        assertEquals("stream", edit.pageId)
        assertEquals(Json.parseToJsonElement("""{"type":"media","command":"playPause"}"""), action(edit))
        assertEquals("media-play-pause", assertIs<KeyActionsEvent.Saved>(h.events.single()).keyId)
    }

    @Test
    fun `the shortcut form records keys, suggests the label and checks before saving`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.Change("site", "Docs"), PickerTab.Actions)
        h.vm.chooseEntry("shortcut")
        h.vm.submit()
        assertEquals("Click the box and press the shortcut first.", h.vm.state.value.error)
        assertTrue(h.editor.edits.isEmpty())

        h.vm.recordKey(ShortcutRecorder.KeyPress("MetaLeft", "Meta", meta = true))
        assertEquals("⌘…", h.vm.state.value.form!!.pendingKeys)
        h.vm.recordKey(ShortcutRecorder.KeyPress("Digit4", meta = true, shift = true))
        val form = h.vm.state.value.form!!
        assertEquals(listOf("shift", "cmd", "4"), form.keys)
        assertEquals("⇧⌘4", form.label)

        h.vm.setLabel("Snap")
        h.vm.recordKey(ShortcutRecorder.KeyPress("KeyC", meta = true))
        assertEquals("Snap", h.vm.state.value.form!!.label, "a typed label is kept")
        h.vm.recordKey(ShortcutRecorder.KeyPress("Semicolon", ";", ctrl = true))
        assertNotNull(h.vm.state.value.form!!.recorderMessage)

        h.vm.submit()
        val edit = assertIs<ProfileEdit.ReplaceAction>(h.editor.edits.single())
        assertEquals("site", edit.keyId)
        assertEquals("Snap", edit.key.label)
        assertEquals("hotkey", action(edit)["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a path comes only from the dialog`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        h.vm.chooseEntry("open-path")
        h.vm.submit()
        assertEquals("Choose a file or folder first.", h.vm.state.value.error)

        h.vm.choosePath(PathKind.Folder)
        assertEquals("Projects", h.vm.state.value.form!!.label)
        h.vm.submit()
        val edit = assertIs<ProfileEdit.AddKey>(h.editor.edits.single())
        assertTrue(action(edit).toString().contains("/Users/me/Projects"), action(edit).toString())
    }

    @Test
    fun `a cancelled dialog changes nothing`() = runTest {
        val h = harness(picked = null)
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        h.vm.chooseEntry("open-path")
        h.vm.choosePath(PathKind.File)
        assertNull(h.vm.state.value.form!!.picked)
    }

    @Test
    fun `the url form suggests the host and the catalogue refuses bad input`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        h.vm.chooseEntry("open-website")
        h.vm.setUrl("www.example.org/docs")
        assertEquals("example.org", h.vm.state.value.form!!.label)
        h.vm.setUrl("javascript:alert(1)")
        h.vm.submit()
        assertNotNull(h.vm.state.value.error)
        assertTrue(h.editor.edits.isEmpty())
        assertTrue(h.vm.state.value.open)
    }

    @Test
    fun `a gesture gets a single action`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.Gesture("play", "Play", KeyGesture.Hold), PickerTab.Actions)
        assertEquals("Hold on “Play”", h.vm.state.value.title)
        h.vm.chooseEntry("mute")
        h.vm.submit()
        val edit = assertIs<ProfileEdit.SetGestureAction>(h.editor.edits.single())
        assertEquals(KeyGesture.Hold, edit.gesture)
        assertEquals("media", action(edit)["type"]!!.jsonPrimitive.content)
        assertNotNull(h.editor.deck.value.readyConfig!!.findKey("play")!!.holdAction)
    }

    @Test
    fun `a step goes to the steps editor, not to the deck`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.Step, PickerTab.Actions)
        h.vm.chooseEntry("play-pause")
        h.vm.submit()
        assertEquals("play-pause", assertIs<StepRequest.Entry>(h.steps.single()).entryId)
        assertTrue(h.editor.edits.isEmpty())
        assertFalse(h.vm.state.value.open)

        h.vm.open(PickTarget.Step, PickerTab.Apps)
        h.vm.chooseApp(h.vm.state.value.shownApps.first())
        assertEquals(StepRequest.App("/Applications/Safari.app"), h.steps.last())
    }

    @Test
    fun `a refused step stays open with the reason`() = runTest {
        val h = harness(stepAnswer = "A key can have at most 20 steps.")
        h.vm.open(PickTarget.Step, PickerTab.Actions)
        h.vm.chooseEntry("play-pause")
        h.vm.submit()
        assertEquals("A key can have at most 20 steps.", h.vm.state.value.error)
        assertTrue(h.vm.state.value.open)
    }

    @Test
    fun `multiple steps opens the steps editor for a new key`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("stream", 3), PickerTab.Actions)
        assertTrue(h.vm.state.value.groups.any { it.id == "Sequences" })
        h.vm.chooseEntry(ActionPickerPresenter.SEQUENCE_ENTRY_ID)
        assertEquals(listOf<Pair<String, Int?>>("stream" to 3), h.newSteps)
        assertFalse(h.vm.state.value.open)
    }

    @Test
    fun `a full page puts the key on a new page and says so`() = runTest {
        val editor = FakeDeckEditorApi(
            Json.parseToJsonElement(
                """{"name":"T","columns":1,"rows":1,"pages":[{"id":"p","name":"P","keys":[{"id":"a","slot":0,"label":"A","action":{"type":"media","command":"mute"}}]}]}""",
            ) as JsonObject,
        )
        val h = harness(editor)
        h.vm.open(PickTarget.AddKey("p"), PickerTab.Actions)
        h.vm.chooseEntry("play-pause")
        h.vm.submit()
        val saved = assertIs<KeyActionsEvent.Saved>(h.events.single())
        assertEquals("That page was full, so the key went on a new page.", saved.message)
    }

    @Test
    fun `a conflict closes the picker and is reported`() = runTest {
        val h = harness(FakeDeckEditorApi().apply { conflictNext = true })
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        h.vm.chooseEntry("play-pause")
        h.vm.submit()
        assertIs<KeyActionsEvent.Conflict>(h.events.single())
        assertFalse(h.vm.state.value.open)
    }

    @Test
    fun `unavailable entries cannot be chosen`() = runTest {
        val h = harness(platform = Platform.Windows)
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        val unavailable = h.vm.state.value.groups.flatMap { it.entries }.first { !it.available }
        h.vm.chooseEntry(unavailable.id)
        assertNull(h.vm.state.value.form)
    }

    // ---- review fixes: stale panels, double submits ----

    private val sampleJson get() = Json.parseToJsonElement(FakeDeckEditorApi.SAMPLE_PROFILE) as JsonObject

    @Test
    fun `review - saves carry the deck the picker was opened on`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("main"), PickerTab.Apps)
        h.vm.chooseApp(h.vm.state.value.shownApps.first())
        assertEquals("default", assertNotNull(h.editor.guards.single()).deckId)
    }

    @Test
    fun `review - a deck switch closes the open picker and says nothing was saved`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.Change("play", "Play"), PickerTab.Actions)
        h.editor.replace(sampleJson, deckId = "copy") // duplicated deck: same key ids

        assertFalse(h.vm.state.value.open)
        assertEquals(KeyActionsEvent.Conflict(PANEL_CLOSED_ON_SWITCH), h.events.single())
        assertTrue(h.editor.edits.isEmpty())
    }

    @Test
    fun `review - an outside edit of the same deck keeps the picker open`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("main"), PickerTab.Apps)
        h.editor.replace(JsonObject(sampleJson + ("name" to kotlinx.serialization.json.JsonPrimitive("Renamed"))))
        assertTrue(h.vm.state.value.open)
        assertTrue(h.events.isEmpty())
    }

    @Test
    fun `review - a double click on an app while saving adds it once`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val fake = FakeDeckEditorApi()
        val slow = object : dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi by fake {
            override suspend fun apply(edit: ProfileEdit, guard: dev.youdroid.mobideck.desktop.server.editor.EditGuard?) =
                gate.await().let { fake.apply(edit, guard) }
        }
        val h = harnessOver(slow, fake)
        h.vm.open(PickTarget.AddKey("main"), PickerTab.Apps)
        val app = h.vm.state.value.shownApps.first()
        h.vm.chooseApp(app)
        assertTrue(h.vm.state.value.busy)
        h.vm.chooseApp(app)
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, fake.edits.size)
        assertFalse(h.vm.state.value.open)
    }

    private fun TestScope.harnessOver(api: dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi, fake: FakeDeckEditorApi): Harness {
        val events = mutableListOf<KeyActionsEvent>()
        val apps = FakeAppCatalog()
        val vm = ActionPickerViewModel(
            editor = api,
            catalog = ReferenceActionCatalog(),
            apps = apps,
            platform = Platform.Mac,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            pathChooser = PathChooser { null },
            onEvent = { events += it },
        )
        return Harness(fake, apps, vm, events, mutableListOf(), mutableListOf())
    }

    // ---- live keys and toggles (KEYSTATE-LIVE; action-catalog-live.test.ts through the picker) ----

    @Test
    fun `the Live and toggles group offers live keys and toggles, dimming what this computer lacks`() = runTest {
        val mac = harness()
        mac.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        val live = mac.vm.state.value.groups.first { it.name == "Live & toggles" }
        val ids = live.entries.map { it.id }
        for (id in listOf("live-cpu", "live-memory", "live-battery", "live-clock", "live-now-playing", "live-unread-mail", "toggle-mute", "toggle-mic")) {
            assertTrue(id in ids, "$id in $ids")
        }
        assertTrue(live.entries.all { it.available }, "all of them work on a Mac")

        val windows = harness(platform = Platform.Windows)
        windows.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        val onWindows = windows.vm.state.value.groups.first { it.name == "Live & toggles" }.entries.associateBy { it.id }
        assertFalse(onWindows.getValue("live-now-playing").available, "now playing reads Spotify / Music on macOS only")
        assertFalse(onWindows.getValue("toggle-mic").available)
        assertTrue(onWindows.getValue("live-cpu").available)
    }

    @Test
    fun `choosing a live entry adds a live key with no action`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        h.vm.chooseEntry("live-cpu")
        assertEquals("CPU", h.vm.state.value.form!!.label)
        h.vm.submit()
        val key = assertIs<ProfileEdit.AddKey>(h.editor.edits.single()).key
        assertEquals<Any?>(Json.parseToJsonElement("""{"source":"cpu"}"""), key.live)
        assertNull(key.action)
        assertNull(key.toggle)
        assertEquals("live-cpu", assertIs<KeyActionsEvent.Saved>(h.events.single()).keyId)
    }

    @Test
    fun `now playing is a live key that also plays and pauses, a toggle entry carries its on look`() = runTest {
        val h = harness()
        h.vm.open(PickTarget.AddKey("stream"), PickerTab.Actions)
        h.vm.chooseEntry("live-now-playing")
        h.vm.submit()
        val playing = assertIs<ProfileEdit.AddKey>(h.editor.edits.last()).key
        assertEquals<Any?>(Json.parseToJsonElement("""{"source":"nowPlaying"}"""), playing.live)
        assertEquals<Any?>(Json.parseToJsonElement("""{"type":"media","command":"playPause"}"""), playing.action)

        h.vm.open(PickTarget.Change("site", "Docs"), PickerTab.Actions)
        h.vm.chooseEntry("toggle-mute")
        h.vm.submit()
        val muted = assertIs<ProfileEdit.ReplaceAction>(h.editor.edits.last()).key
        assertEquals<Any?>(Json.parseToJsonElement("""{"builtin":"mute","onLabel":"Muted","onIcon":"mute"}"""), muted.toggle)
        assertNull(muted.action)
    }
}
