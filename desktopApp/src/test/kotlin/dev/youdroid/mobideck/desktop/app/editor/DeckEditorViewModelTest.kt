package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.StarterActionCatalog
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeImagesApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeInstalledApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DeckEditorViewModelTest {
    private fun TestScope.viewModel(editor: FakeDeckEditorApi = FakeDeckEditorApi()) = DeckEditorViewModel(
        editor,
        StarterActionCatalog(),
        FakeInstalledApps(),
        FakeImagesApi(),
        Platform.Mac,
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
    )

    @Test
    fun `shows visible pages first and the selected page's grid`() = runTest {
        val editor = FakeDeckEditorApi()
        val vm = viewModel(editor)
        vm.load()
        val state = vm.state.value
        assertEquals(1, editor.reloads)
        assertEquals("Studio", state.deckName)
        assertEquals(listOf("main", "stream", "tools"), state.pages.map { it.id })
        assertEquals("main", state.selectedPageId)
        assertEquals(8, state.cells.size)
        assertEquals(KeyCell(1, "mute", "Mute", icon = "mute", background = "#1E3A5F"), state.cells[1])
        assertEquals("tools", state.cells[4].folder)
        assertEquals(KeyCell(3), state.cells[3])

        vm.selectPage("tools")
        assertEquals(listOf(0), vm.state.value.cells.filter { it.keyId != null }.map { it.slot })
        assertTrue(vm.state.value.cells[0].back)
    }

    @Test
    fun `an applied edit selects what it made, a refused one shows why`() = runTest {
        val vm = viewModel()
        vm.selectPage("stream")
        vm.apply(ProfileEdit.AddKey("stream", dev.youdroid.mobideck.desktop.server.editor.NewKey("sound-mute", "Mute", icon = "mute")
            .copy(action = kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("media")); put("command", kotlinx.serialization.json.JsonPrimitive("mute")) })))
        assertEquals("stream", vm.state.value.selectedPageId)
        assertEquals("sound-mute", vm.state.value.selectedKeyId)

        vm.apply(ProfileEdit.AddFolder("stream", "Scenes"))
        assertEquals("scenes", vm.state.value.selectedPageId, "a new folder opens its page")
        assertTrue(vm.state.value.cells[0].back)

        vm.apply(ProfileEdit.RemovePage("main"))
        assertNotNull(vm.state.value.notice)
        vm.dismissNotice()
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `a conflict is reported`() = runTest {
        val editor = FakeDeckEditorApi().apply { conflictNext = true }
        val vm = viewModel(editor)
        vm.apply(ProfileEdit.RenameKey("play", "Go"))
        assertTrue(vm.state.value.notice!!.contains("changed on disk"))
    }

    @Test
    fun `a missing profile is unavailable`() = runTest {
        val vm = viewModel(FakeDeckEditorApi(profile = null))
        assertNotNull(vm.state.value.unavailable)
        assertEquals(emptyList(), vm.state.value.cells)
    }
}
