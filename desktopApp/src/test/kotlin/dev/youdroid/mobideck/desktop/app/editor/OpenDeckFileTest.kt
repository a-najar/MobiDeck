package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.StarterActionCatalog
import dev.youdroid.mobideck.desktop.server.desktop.OpenFileResult
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeImagesApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeInstalledApps
import java.nio.file.Paths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** D9: "Open profile.json" from the editor's toolbar and its error banner. */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenDeckFileTest {
    private fun TestScope.viewModel(editor: FakeDeckEditorApi) = DeckEditorViewModel(
        editor,
        StarterActionCatalog(),
        FakeInstalledApps(),
        FakeImagesApi(),
        Platform.Mac,
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
    )

    @Test
    fun `open asks the editor to open the deck file and shows nothing when it worked`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.openDeckFile()
        assertEquals(1, editor.opens)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `a failed open shows its message as an error notice`() = runTest {
        val editor = FakeDeckEditorApi().apply { openAnswer = OpenFileResult.Failed("Cannot open profile.json (no app opens .json files?).") }
        val vm = viewModel(editor)
        vm.openDeckFile()
        assertEquals(EditorNotice("Cannot open profile.json (no app opens .json files?).", NoticeTone.Error), vm.state.value.notice)
    }

    @Test
    fun `an unavailable deck exposes its file for the banner, and none without a file`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        val path = Paths.get("/tmp/home/profile.json")
        editor.deck.value = DeckDocument.Unavailable("profile.json has errors", path)
        assertEquals("profile.json has errors", vm.state.value.unavailable)
        assertEquals(path.toString(), vm.state.value.unavailablePath)
        editor.deck.value = DeckDocument.Unavailable("profile.json does not exist yet.")
        assertNull(vm.state.value.unavailablePath)
    }
}
