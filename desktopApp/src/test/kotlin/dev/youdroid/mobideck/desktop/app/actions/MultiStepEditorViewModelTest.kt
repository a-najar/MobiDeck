package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.ActionParams
import dev.youdroid.mobideck.desktop.server.catalog.PickedPaths
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.StepRequest
import dev.youdroid.mobideck.desktop.server.catalog.StepView
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeAppCatalog
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MultiStepEditorViewModelTest {
    private class Harness(
        val editor: FakeDeckEditorApi,
        val vm: MultiStepEditorViewModel,
        val events: MutableList<KeyActionsEvent>,
        val stepPickers: MutableList<Unit>,
        val gesturePickers: MutableList<Triple<String, String, KeyGesture>>,
    )

    private fun TestScope.harness(editor: FakeDeckEditorApi = FakeDeckEditorApi()): Harness {
        val events = mutableListOf<KeyActionsEvent>()
        val stepPickers = mutableListOf<Unit>()
        val gesturePickers = mutableListOf<Triple<String, String, KeyGesture>>()
        val vm = MultiStepEditorViewModel(
            editor = editor,
            catalog = ReferenceActionCatalog(),
            context = AppCatalogContext(Platform.Mac, PickedPaths(), FakeAppCatalog()),
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            openStepPicker = { stepPickers += Unit },
            openGesturePicker = { k, l, g -> gesturePickers += Triple(k, l, g) },
            onEvent = { events += it },
        )
        return Harness(editor, vm, events, stepPickers, gesturePickers)
    }

    private val ui get() = { h: Harness -> assertNotNull(h.vm.state.value.editor) }

    @Test
    fun `a new multi-step key needs at least one real step`() = runTest {
        val h = harness()
        h.vm.openForNewKey("stream")
        var editor = ui(h)
        assertEquals("New multi-step key", editor.title)
        assertTrue(editor.showLabel)
        assertEquals("Steps", editor.label)

        h.vm.save()
        assertEquals("Add at least one step.", ui(h).error)
        h.vm.addPause()
        h.vm.save()
        assertEquals("Add at least one step that does something (not only pauses).", ui(h).error)

        assertNull(h.vm.addStep(StepRequest.Entry("play-pause", ActionParams())))
        assertNull(h.vm.addStep(StepRequest.App("/Applications/Safari.app")))
        h.vm.setLabel("Morning")
        editor = ui(h)
        assertEquals(3, editor.steps.size)
        assertEquals("Pauses add up to 0.7 s (at most 60 s).", editor.totalText)

        h.vm.save()
        val edit = assertIs<ProfileEdit.AddKey>(h.editor.edits.single())
        assertEquals("multi-morning", edit.key.idBase)
        assertEquals("Morning", edit.key.label)
        assertEquals("multi", edit.key.action!!["type"]!!.jsonPrimitive.content)
        assertEquals(3, (edit.key.action!!["actions"] as JsonArray).size)
        assertNull(h.vm.state.value.editor)
        assertIs<KeyActionsEvent.Saved>(h.events.single())
    }

    @Test
    fun `steps from outside the catalogue are refused`() = runTest {
        val h = harness()
        h.vm.openForNewKey("stream")
        assertNotNull(h.vm.addStep(StepRequest.App("/Applications/Evil.app")))
        assertNotNull(h.vm.addStep(StepRequest.Entry("no-such-entry", ActionParams())))
        assertTrue(ui(h).steps.isEmpty())
    }

    @Test
    fun `an existing key keeps its steps, reorders and saves its tap`() = runTest {
        val h = harness()
        h.vm.openForKey("play", KeyGesture.Tap)
        var editor = ui(h)
        assertEquals("Steps of “Play”", editor.title)
        assertEquals(StepRequest.Keep(0), editor.steps.single().request)

        h.vm.requestStep()
        assertEquals(1, h.stepPickers.size)
        h.vm.addStep(StepRequest.Entry("mute", ActionParams()))
        h.vm.move(1, -1)
        editor = ui(h)
        assertEquals(listOf("mute", "keep"), editor.steps.map { if (it.request is StepRequest.Keep) "keep" else (it.request as StepRequest.Entry).entryId })
        h.vm.setDelay("120")
        h.vm.save()

        val edit = assertIs<ProfileEdit.SetGestureAction>(h.editor.edits.single())
        assertEquals(KeyGesture.Tap, edit.gesture)
        assertEquals("Play", edit.label)
        val steps = edit.action["actions"] as JsonArray
        assertEquals(listOf("mute", "playPause"), steps.map { (it as kotlinx.serialization.json.JsonObject)["command"]!!.jsonPrimitive.content })
    }

    @Test
    fun `pauses are checked as typed and on save`() = runTest {
        val h = harness()
        h.vm.openForKey("play", KeyGesture.Tap)
        h.vm.addPause()
        h.vm.setPause(1, "abc")
        assertTrue(ui(h).steps[1].invalid)
        h.vm.save()
        assertEquals("Each pause must be 0–10000 ms.", ui(h).error)
        h.vm.setPause(1, "250")
        assertEquals(StepView.Delay(250), ui(h).steps[1].view)
        h.vm.setDelay("")
        h.vm.save()
        assertTrue(ui(h).error!!.startsWith("The pause between steps"))
        h.vm.remove(1)
        assertEquals(1, ui(h).steps.size)
        assertTrue(h.editor.edits.isEmpty())
    }

    @Test
    fun `hold and double-tap panel chooses, edits and removes`() = runTest {
        val h = harness()
        h.vm.openGestures("play")
        var gestures = assertNotNull(h.vm.state.value.gestures)
        assertEquals(listOf(KeyGesture.Hold, KeyGesture.Double), gestures.rows.map { it.gesture })
        assertTrue(gestures.rows.all { it.summary == null })
        assertEquals("Nothing: holding the key is a normal tap.", gestures.rows[0].emptyText)

        h.vm.chooseGestureAction(KeyGesture.Double)
        assertEquals(Triple("play", "Play", KeyGesture.Double), h.gesturePickers.single())

        h.vm.editGestureSteps(KeyGesture.Hold)
        var editor = ui(h)
        assertEquals("Hold on “Play”", editor.title)
        assertTrue(!editor.showLabel)
        assertTrue(editor.hint.contains("held for half a second"))
        h.vm.addStep(StepRequest.Entry("mute", ActionParams()))
        h.vm.save()
        assertEquals("Hold action saved.", (h.events.last() as KeyActionsEvent.Saved).message)

        gestures = assertNotNull(h.vm.state.value.gestures)
        assertNotNull(gestures.rows[0].summary, "the panel follows the deck")

        h.vm.removeGestureAction(KeyGesture.Hold)
        assertEquals(ProfileEdit.ClearGestureAction("play", KeyGesture.Hold), h.editor.edits.last())
        assertNull(assertNotNull(h.vm.state.value.gestures).rows[0].summary)
        editor = h.vm.state.value.editor ?: return@runTest
        error("the steps editor should be closed: $editor")
    }

    @Test
    fun `unknown keys show a notice`() = runTest {
        val h = harness()
        h.vm.openForKey("missing", KeyGesture.Tap)
        assertNull(h.vm.state.value.editor)
        assertNotNull(h.vm.state.value.notice)
        h.vm.dismissNotice()
        assertNull(h.vm.state.value.notice)
    }

    @Test
    fun `total pause and move helpers (multistep ts)`() {
        val action = StepView.Action(dev.youdroid.mobideck.desktop.server.catalog.ActionSummary("play", "Play", null))
        assertEquals(0, MultiStepEditorViewModel.totalPauseMs(listOf(action), 500))
        assertEquals(0, MultiStepEditorViewModel.totalPauseMs(emptyList(), 500))
        assertEquals(1500 + 200, MultiStepEditorViewModel.totalPauseMs(listOf(action, StepView.Delay(1500), action), 100))
        assertEquals(listOf(2, 1, 3), MultiStepEditorViewModel.moved(listOf(1, 2, 3), 1, -1))
        assertEquals(listOf(1, 3, 2), MultiStepEditorViewModel.moved(listOf(1, 2, 3), 1, 1))
        assertEquals(listOf(1, 2, 3), MultiStepEditorViewModel.moved(listOf(1, 2, 3), 0, -1))
        assertEquals(listOf(1, 2, 3), MultiStepEditorViewModel.moved(listOf(1, 2, 3), 2, 1))
        assertEquals("Shortcut · ⌘C", summaryText("Shortcut", "⌘C"))
        assertEquals("Mute", summaryText("Mute", ""))
    }

    // ---- review fixes: the docked steps editor never saves a stale list ----

    private val sampleJson get() = kotlinx.serialization.json.Json.parseToJsonElement(FakeDeckEditorApi.SAMPLE_PROFILE) as kotlinx.serialization.json.JsonObject

    @Test
    fun `review - the steps editor closes when its key's action is replaced elsewhere`() = runTest {
        val h = harness()
        h.vm.openForKey("play", KeyGesture.Tap)
        assertNotNull(h.vm.state.value.editor)
        // A label change elsewhere does not touch the steps.
        h.editor.apply(ProfileEdit.RenameKey("play", "Go"))
        assertNotNull(h.vm.state.value.editor)
        // "Change…" in the inspector replaced the action through the picker.
        val mute = kotlinx.serialization.json.Json.parseToJsonElement("""{ "type": "media", "command": "mute" }""") as kotlinx.serialization.json.JsonObject
        h.editor.apply(ProfileEdit.SetGestureAction("play", KeyGesture.Tap, mute))

        assertNull(h.vm.state.value.editor)
        assertEquals(KeyActionsEvent.Conflict(MultiStepEditorViewModel.STEPS_CLOSED_ON_CHANGE), h.events.single())
    }

    @Test
    fun `review - a deck switch closes the steps editor and the gestures panel`() = runTest {
        val h = harness()
        h.vm.openForKey("play", KeyGesture.Tap)
        h.vm.openGestures("mute")
        h.editor.replace(sampleJson, deckId = "copy")

        assertNull(h.vm.state.value.editor)
        assertNull(h.vm.state.value.gestures)
        assertEquals(KeyActionsEvent.Conflict(PANEL_CLOSED_ON_SWITCH), h.events.single())
    }

    @Test
    fun `review - a save sends the key guard it was opened with, and its own save does not close it as stale`() = runTest {
        val h = harness()
        h.vm.openForKey("play", KeyGesture.Tap)
        h.vm.addPause()
        h.vm.save()
        val guard = assertNotNull(h.editor.guards.single())
        assertEquals("default", guard.deckId)
        assertEquals("play", guard.key?.keyId)
        assertIs<KeyActionsEvent.Saved>(h.events.single())
    }
}
