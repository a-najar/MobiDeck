package dev.youdroid.mobideck.desktop.app.clipboard

import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryState
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryClipboardHistoryStore
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.snippets.SnippetConfig
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The Clipboard screen's view model over the fakes: the history switch (app/clipboard-model.test.ts)
 * and the snippet library (app/renderer/clipboard.ts behaviour) through the real edit transforms.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardViewModelTest {
    private fun TestScope.uiScope() = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))

    private fun deck(snippets: String = "") = Json.parseToJsonElement(
        """{"name":"P","columns":3,"rows":2,"pages":[{"id":"main","name":"Main","keys":[
          {"id":"k","slot":0,"label":"K","action":{"type":"snippet","snippet":"used"}}]}],
          "snippets":[{"id":"used","name":"Used","text":"in use"}$snippets]}""",
    ) as JsonObject

    private class Fixture(val vm: ClipboardViewModel, val history: InMemoryClipboardHistoryStore, val editor: FakeDeckEditorApi)

    private fun TestScope.fixture(
        history: InMemoryClipboardHistoryStore? = InMemoryClipboardHistoryStore(),
        editor: FakeDeckEditorApi = FakeDeckEditorApi(deck()),
    ): Fixture {
        val vm = ClipboardViewModel(history, editor, uiScope())
        return Fixture(vm, history ?: InMemoryClipboardHistoryStore(), editor)
    }

    // ---- app/clipboard-model.test.ts ----

    @Test
    fun `the view is off and unavailable without a history`() {
        assertEquals(ClipboardSettingsView(available = false, enabled = false, maxItems = 8), ClipboardSettingsView.of(null))
        val view = ClipboardSettingsView.of(null)
        assertEquals(1, view.minItems)
        assertEquals(20, view.maxItemsLimit)
        assertEquals("Not available in this build.", view.stateLine)
        assertFalse(view.maxItemsEnabled)
        val on = ClipboardSettingsView.of(ClipboardHistoryState(ClipboardHistorySettings(enabled = true, maxItems = 5), items = listOf("secret")))
        assertTrue(on.enabled)
        assertEquals("On · last 5 copies, in memory only", on.stateLine)
        assertFalse(on.toString().contains("secret"), "the window's view never carries the items")
        assertEquals("Off", ClipboardSettingsView.of(ClipboardHistoryState()).stateLine)
    }

    @Test
    fun `switching the history and the number of copies goes through the store`() = runTest {
        val f = fixture()
        f.vm.load()
        assertEquals(1, f.history.loads)
        assertFalse(f.vm.state.value.settings.maxItemsEnabled)
        f.vm.setHistoryEnabled(true)
        assertTrue(f.vm.state.value.settings.enabled)
        assertTrue(f.vm.state.value.settings.maxItemsEnabled)
        f.vm.setMaxItems(3)
        f.vm.setMaxItems(99)
        f.vm.setMaxItems(-4)
        assertEquals(
            listOf(ClipboardHistorySettings(true, 8), ClipboardHistorySettings(true, 3), ClipboardHistorySettings(true, 20), ClipboardHistorySettings(true, 1)),
            f.history.savedSettings,
        )
        f.vm.setMaxItems(1)
        assertEquals(4, f.history.savedSettings.size, "an unchanged value is not saved again")
    }

    @Test
    fun `a refused save shows the reason until the next good one`() = runTest {
        val f = fixture()
        f.history.saveAnswer = SettingsResult.Failed("settings.json has errors; fix it first")
        f.vm.setHistoryEnabled(true)
        assertEquals(ClipboardNotice("settings.json has errors; fix it first", ClipboardNoticeTone.Error), f.vm.state.value.notice)
        assertFalse(f.vm.state.value.settings.enabled)
        f.history.saveAnswer = null
        f.vm.setHistoryEnabled(true)
        assertNull(f.vm.state.value.notice)
    }

    @Test
    fun `without a history store the switch does nothing`() = runTest {
        val vm = ClipboardViewModel(null, FakeDeckEditorApi(deck()), uiScope())
        vm.load()
        vm.setHistoryEnabled(true)
        assertFalse(vm.state.value.settings.available)
        assertFalse(vm.state.value.settings.enabled)
    }

    @Test
    fun `a settings problem from the store is shown`() = runTest {
        val history = object : dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryStore by InMemoryClipboardHistoryStore() {
            override val state = kotlinx.coroutines.flow.MutableStateFlow(ClipboardHistoryState(problem = "settings.json is invalid"))
        }
        val vm = ClipboardViewModel(history, FakeDeckEditorApi(deck()), uiScope())
        assertEquals("settings.json is invalid", vm.state.value.settings.problem)
    }

    @Test
    fun `add clipboard page adds the page and says so`() = runTest {
        val f = fixture()
        f.vm.addClipboardPage()
        assertEquals(ProfileEdit.AddClipboardPage(), f.editor.edits.single())
        assertEquals(ClipboardNotice(ClipboardViewModel.PAGE_ADDED), f.vm.state.value.notice)
        f.vm.dismissNotice()
        assertNull(f.vm.state.value.notice)
    }

    // ---- snippet library ----

    @Test
    fun `lists the active deck's snippets and follows deck changes`() = runTest {
        val f = fixture()
        assertEquals(listOf(SnippetConfig("used", "Used", "in use")), f.vm.state.value.snippets?.items)
        f.editor.replace(deck(""",{"id":"b","name":"B","text":"bee"}"""))
        assertEquals(listOf("used", "b"), f.vm.state.value.snippets?.items?.map { it.id })
        f.editor.deck.value = DeckDocument.Unavailable("profile.json is invalid")
        assertNull(f.vm.state.value.snippets)
        assertEquals("profile.json is invalid", f.vm.state.value.deckProblem)
        f.vm.newSnippet()
        assertNull(f.vm.state.value.draft, "no dialog while the deck can't be edited")
    }

    @Test
    fun `previews are one line of at most 60 chars`() {
        assertEquals("a b c", SnippetLibraryView.preview("  a\n b\tc "))
        val long = SnippetLibraryView.preview("x".repeat(80))
        assertEquals(60, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun `a new snippet is added with an id from its name`() = runTest {
        val f = fixture()
        f.vm.newSnippet()
        assertEquals(SnippetDraft(id = null), f.vm.state.value.draft)
        assertEquals("New snippet", f.vm.state.value.draft?.title)
        f.vm.setDraftName("Email sign-off")
        f.vm.setDraftText("Best,")
        f.vm.insertPlaceholder("{date}")
        f.vm.insertPlaceholder("{clipboard} ", selection = 0..-1)
        f.vm.saveDraft()
        assertEquals(ProfileEdit.SetSnippet(null, "Email sign-off", "{clipboard} Best,{date}"), f.editor.edits.single())
        assertNull(f.vm.state.value.draft)
        assertEquals("email-sign-off", f.vm.state.value.snippets?.items?.last()?.id)
    }

    @Test
    fun `blank fields are caught before the edit and refusals show in the dialog`() = runTest {
        val f = fixture()
        f.vm.newSnippet()
        f.vm.saveDraft()
        assertEquals("Give the snippet a name.", f.vm.state.value.draft?.error)
        f.vm.setDraftName("A")
        assertNull(f.vm.state.value.draft?.error, "typing clears the error")
        f.vm.saveDraft()
        assertEquals("Enter the text of the snippet.", f.vm.state.value.draft?.error)
        assertTrue(f.editor.edits.isEmpty())
        f.vm.setDraftText("Hi {name}")
        f.vm.saveDraft()
        assertTrue(assertNotNull(f.vm.state.value.draft?.error).contains("placeholder"))
    }

    @Test
    fun `the dialog caps name and text at the reference limits`() = runTest {
        val f = fixture()
        f.vm.newSnippet()
        f.vm.setDraftName("n".repeat(40))
        f.vm.setDraftText("t".repeat(2_100))
        assertEquals(32, f.vm.state.value.draft?.name?.length)
        assertEquals(2_000, f.vm.state.value.draft?.text?.length)
        f.vm.insertPlaceholder("{date}")
        assertEquals(2_000, f.vm.state.value.draft?.text?.length, "a chip that doesn't fit is ignored")
    }

    @Test
    fun `editing changes the snippet in place`() = runTest {
        val f = fixture()
        f.vm.editSnippet("used")
        assertEquals(SnippetDraft("used", "Used", "in use"), f.vm.state.value.draft)
        assertEquals("Edit snippet", f.vm.state.value.draft?.title)
        f.vm.setDraftText("still in use {time}")
        f.vm.saveDraft()
        assertEquals(ProfileEdit.SetSnippet("used", "Used", "still in use {time}"), f.editor.edits.single())
        assertEquals("still in use {time}", f.vm.state.value.snippets?.items?.single()?.text)
        f.vm.editSnippet("gone")
        assertNull(f.vm.state.value.draft)
    }

    @Test
    fun `delete needs a second press and a used snippet is refused with the reason`() = runTest {
        val f = fixture(editor = FakeDeckEditorApi(deck(""",{"id":"free","name":"Free","text":"x"}""")))
        f.vm.editSnippet("used")
        f.vm.deleteDraftSnippet()
        assertTrue(f.vm.state.value.draft?.deleteArmed == true)
        assertTrue(f.editor.edits.isEmpty())
        f.vm.deleteDraftSnippet()
        assertEquals(ProfileEdit.RemoveSnippet("used"), f.editor.edits.single())
        assertEquals("This snippet is used by a key. Change or remove that key first.", f.vm.state.value.draft?.error)
        assertFalse(f.vm.state.value.draft?.deleteArmed == true)

        f.vm.editSnippet("free")
        f.vm.deleteDraftSnippet()
        f.vm.deleteDraftSnippet()
        assertNull(f.vm.state.value.draft)
        assertEquals(listOf("used"), f.vm.state.value.snippets?.items?.map { it.id })
    }

    @Test
    fun `an armed delete disarms after three seconds`() = runTest {
        val f = fixture()
        f.vm.editSnippet("used")
        f.vm.deleteDraftSnippet()
        advanceTimeBy(ClipboardViewModel.DISARM_MS + 1)
        runCurrent()
        assertFalse(f.vm.state.value.draft?.deleteArmed == true)
        f.vm.deleteDraftSnippet()
        assertTrue(f.editor.edits.isEmpty(), "the first press after disarming only arms again")
    }

    @Test
    fun `a conflict closes the dialog and shows the reason`() = runTest {
        val f = fixture()
        f.vm.editSnippet("used")
        f.editor.conflictNext = true
        f.vm.saveDraft()
        assertNull(f.vm.state.value.draft)
        assertEquals(ClipboardNoticeTone.Error, f.vm.state.value.notice?.tone)
    }

    @Test
    fun `new snippet is refused when the library is full`() = runTest {
        val full = (1..99).joinToString("") { """,{"id":"s$it","name":"S","text":"x"}""" }
        val f = fixture(editor = FakeDeckEditorApi(deck(full)))
        assertFalse(f.vm.state.value.snippets!!.canAdd)
        f.vm.newSnippet()
        assertNull(f.vm.state.value.draft)
        f.vm.closeDraft()
    }
}
