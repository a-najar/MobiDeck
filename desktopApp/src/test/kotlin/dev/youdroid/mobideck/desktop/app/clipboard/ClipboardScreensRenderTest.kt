package dev.youdroid.mobideck.desktop.app.clipboard

import dev.youdroid.mobideck.desktop.app.screens.Screenshots
import dev.youdroid.mobideck.desktop.app.shell.AppDestination
import dev.youdroid.mobideck.desktop.app.shell.AppFrame
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryClipboardHistoryStore
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The Clipboard screen rendered headlessly with fake ports to desktopApp/build/screens/clipboard-*.png
 * (`./gradlew :desktopApp:test --tests '*ClipboardScreensRenderTest'`). CLIPBOARD's own file, so the
 * shared ScreensRenderTest stays untouched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardScreensRenderTest {
    private fun TestScope.uiScope() = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))

    private val actions = ClipboardActions({}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {})

    private val deck = Json.parseToJsonElement(
        """{"name":"Studio","columns":4,"rows":2,"pages":[{"id":"main","name":"Main","keys":[]}],
          "snippets":[
            {"id":"email-sign-off","name":"Email sign-off","text":"Best regards,\nAhmad\n{date}"},
            {"id":"meeting-link","name":"Meeting link","text":"Join here: https://meet.example.com/standup — starts at {time}, see you there!"},
            {"id":"paste-quoted","name":"Quote clipboard","text":"> {clipboard}"}
          ]}""",
    ) as JsonObject

    private fun TestScope.viewModel(history: InMemoryClipboardHistoryStore?, editor: FakeDeckEditorApi = FakeDeckEditorApi(deck)) =
        ClipboardViewModel(history, editor, uiScope())

    private fun render(name: String, vm: ClipboardViewModel, heightDp: Int = Screenshots.WINDOW_HEIGHT_DP) =
        Screenshots.render(name, heightDp = heightDp) {
            AppFrame(AppDestination.Clipboard, {}) { ClipboardScreen(vm.state.value, actions) }
        }

    @Test
    fun `clipboard - history off with three snippets`() = runTest {
        val vm = viewModel(InMemoryClipboardHistoryStore())
        assertTrue(render("clipboard-off", vm, heightDp = 860).length() > 0)
    }

    @Test
    fun `clipboard - history on keeping 12 copies and a page just added`() = runTest {
        val history = InMemoryClipboardHistoryStore(ClipboardHistorySettings(enabled = true, maxItems = 12))
        history.record("never shown in the window")
        val vm = viewModel(history)
        vm.addClipboardPage()
        assertTrue(render("clipboard-on", vm, heightDp = 860).length() > 0)
    }

    @Test
    fun `clipboard - new snippet dialog with an error`() = runTest {
        val vm = viewModel(InMemoryClipboardHistoryStore())
        vm.newSnippet()
        vm.setDraftName("Greeting")
        vm.setDraftText("Hello {name},\nthanks for the note.")
        vm.saveDraft()
        assertTrue(render("clipboard-snippet-dialog", vm).length() > 0)
    }

    @Test
    fun `clipboard - editing a snippet with delete armed`() = runTest {
        val vm = viewModel(InMemoryClipboardHistoryStore())
        vm.editSnippet("email-sign-off")
        vm.deleteDraftSnippet()
        assertTrue(render("clipboard-snippet-delete", vm).length() > 0)
    }

    @Test
    fun `clipboard - settings json broken, deck unreadable`() = runTest {
        val history = InMemoryClipboardHistoryStore().apply { saveAnswer = SettingsResult.Failed("settings.json has errors; fix it first:\n  - clipboardHistory.maxItems: must be an integer 1..20") }
        val editor = FakeDeckEditorApi(deck).apply { deck.value = DeckDocument.Unavailable("profile.json is invalid:\n  - pages[0].name: must be a non-empty string") }
        val vm = viewModel(history, editor)
        vm.setHistoryEnabled(true)
        assertTrue(render("clipboard-errors", vm).length() > 0)
    }

    @Test
    fun `clipboard - no history in this build and no snippets`() = runTest {
        val empty = Json.parseToJsonElement("""{"name":"Studio","columns":4,"rows":2,"pages":[{"id":"main","name":"Main","keys":[]}]}""") as JsonObject
        val vm = viewModel(null, FakeDeckEditorApi(empty))
        assertTrue(render("clipboard-unavailable", vm).length() > 0)
    }
}
