package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.FollowApps
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeInstalledApps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@OptIn(ExperimentalCoroutinesApi::class)
class FollowPanelViewModelTest {
    private val apps = FakeInstalledApps(
        listOf(InstalledApp("Safari", "/Applications/Safari.app"), InstalledApp("Arc", "/Applications/Arc.app"), InstalledApp("Music", "/System/Applications/Music.app")),
    )

    private class Setup(val vm: FollowPanelViewModel, val editor: FakeDeckEditorApi, val page: MutableStateFlow<String?>)

    private fun TestScope.setup(editor: FakeDeckEditorApi = FakeDeckEditorApi(), pageId: String? = "stream"): Setup {
        val page = MutableStateFlow(pageId)
        val vm = FollowPanelViewModel(editor, apps, page, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        return Setup(vm, editor, page)
    }

    private fun FakeDeckEditorApi.followBlock() = (deck.value as DeckDocument.Ready).profile["followApps"]

    @Test
    fun `shows the open page, its apps, the default page and every page as an option`() = runTest {
        val profile = Json.parseToJsonElement(FakeDeckEditorApi.SAMPLE_PROFILE) as JsonObject
        val mapped = JsonObject(
            profile + ("followApps" to Json.parseToJsonElement("""{"apps":[{"match":"OBS","page":"stream"},{"match":"Safari","page":"main"}],"defaultPage":"main"}""")),
        )
        val s = setup(FakeDeckEditorApi(mapped))
        val state = s.vm.state.value
        assertTrue(state.available)
        assertEquals("Stream", state.pageName)
        assertEquals(listOf("OBS"), state.matches)
        assertEquals("main", state.defaultPageId)
        assertEquals(listOf(null, "main", "tools", "stream"), state.options.map { it.pageId })
        assertEquals("Tools (folder)", state.options[2].label)
        assertEquals("OBS brings up “Stream”", state.summary)
        s.page.value = "tools"
        assertEquals(emptyList(), s.vm.state.value.matches)
        assertEquals("No app brings up “Tools” yet", s.vm.state.value.summary)
    }

    @Test
    fun `without a block following is on with nothing mapped, without a page or deck it is unavailable`() = runTest {
        val s = setup()
        assertTrue(s.vm.state.value.enabled)
        assertNull(s.vm.state.value.defaultPageId)
        assertFalse(setup(pageId = null).vm.state.value.available)
        assertFalse(setup(FakeDeckEditorApi(profile = null)).vm.state.value.available)
    }

    @Test
    fun `typing suggests installed apps, adding saves a SetFollowApp with the app's own spelling`() = runTest {
        val s = setup()
        s.vm.toggleExpanded()
        assertTrue(s.vm.state.value.expanded)
        s.vm.setDraft("a")
        assertEquals(listOf("Arc", "Safari"), s.vm.state.value.suggestions, "starts-with first")
        s.vm.setDraft("safari")
        assertTrue(s.vm.state.value.canAdd)
        s.vm.addDraft()
        assertEquals(listOf<ProfileEdit>(ProfileEdit.SetFollowApp("stream", "Safari")), s.editor.edits)
        val state = s.vm.state.value
        assertEquals(listOf("Safari"), state.matches)
        assertEquals("", state.draft)
        assertEquals("“Safari” now brings up “Stream” on your phone.", state.notice?.message)
        assertFalse(state.notice!!.error)
        s.vm.setDraft("saf")
        assertEquals(emptyList(), s.vm.state.value.suggestions, "an app already on this page is not suggested again")
        // A bundle id typed by hand is kept as typed.
        s.vm.setDraft("com.obsproject.obs-studio")
        s.vm.addDraft()
        assertEquals(listOf("Safari", "com.obsproject.obs-studio"), s.vm.state.value.matches)
    }

    @Test
    fun `remove, switch off and the page for other apps`() = runTest {
        val s = setup()
        s.vm.addApp("Music")
        s.vm.removeApp("music")
        s.vm.setDefaultPage("main")
        s.vm.setDefaultPage(null)
        s.vm.setEnabled(false)
        assertEquals(
            listOf<ProfileEdit>(
                ProfileEdit.SetFollowApp("stream", "Music"),
                ProfileEdit.RemoveFollowApp("music"),
                ProfileEdit.SetFollowApps(defaultPage = "main"),
                ProfileEdit.SetFollowApps(defaultPage = FollowApps.NO_DEFAULT),
                ProfileEdit.SetFollowApps(enabled = false),
            ),
            s.editor.edits,
        )
        assertEquals(Json.parseToJsonElement("""{"apps":[],"enabled":false}"""), s.editor.followBlock())
        val state = s.vm.state.value
        assertFalse(state.enabled)
        assertFalse(state.canAdd)
        assertEquals("Off: the phone stays on the page you pick", state.summary)
    }

    @Test
    fun `a refused edit is shown as an error and can be dismissed`() = runTest {
        val s = setup()
        s.vm.addApp("   ")
        assertEquals("Pick an app from the list.", s.vm.state.value.notice?.message)
        assertTrue(s.vm.state.value.notice!!.error)
        s.vm.dismissNotice()
        assertNull(s.vm.state.value.notice)
        s.editor.conflictNext = true
        s.vm.setEnabled(false)
        assertTrue(s.vm.state.value.notice!!.message.contains("changed on disk"))
        assertFalse(s.vm.state.value.busy)
    }

    @Test
    fun `an unexpected failure while saving is shown and does not leave the panel busy`() = runTest {
        val s = setup()
        s.editor.throwNext = IllegalStateException("disk on fire")
        s.vm.setDefaultPage("main")
        assertFalse(s.vm.state.value.busy, "the chips and buttons are usable again")
        assertEquals(FollowNotice(FollowPanelViewModel.SAVE_FAILED, error = true), s.vm.state.value.notice)
        s.vm.setDefaultPage("main")
        assertEquals(2, s.editor.edits.size, "the next edit goes through")
        assertEquals("main", s.vm.state.value.defaultPageId)
    }

    @Test
    fun `a long draft is cut to the limit`() = runTest {
        val s = setup()
        s.vm.setDraft("x".repeat(400))
        assertEquals(256, s.vm.state.value.draft.length)
    }
}
