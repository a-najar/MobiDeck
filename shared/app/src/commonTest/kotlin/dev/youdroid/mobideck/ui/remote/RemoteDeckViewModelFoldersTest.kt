package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.testing.singleComputer

import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckNavigation
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.ShowPageHint
import dev.youdroid.mobideck.testing.FakeDeckRemote
import dev.youdroid.mobideck.testing.FakeDesktopDiscovery
import dev.youdroid.mobideck.testing.InMemoryDeckPreferences
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test

/** v1.4 track T3: folders and follow-the-frontmost-app in the ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteDeckViewModelFoldersTest {

    private val dispatcher = StandardTestDispatcher()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-1")
    private val remote = FakeDeckRemote()
    private val preferences = InMemoryDeckPreferences()

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun key(id: String, slot: Int, folder: String? = null, back: Boolean = false) =
        RemoteKey(id, slot, id, glyph = null, backgroundRgb = null, foregroundRgb = null, folderPageId = folder, isBack = back)

    private val profile = RemoteProfile(
        name = "P",
        columns = 3,
        rows = 2,
        pages = listOf(
            RemotePage("main", "Main", listOf(key("to-tools", 0, folder = "tools"), key("plain", 1))),
            RemotePage("tools", "Tools", listOf(key("tools-back", 0, back = true), key("to-git", 1, folder = "git"), key("inside", 2)), hidden = true),
            RemotePage("browser", "Browser", emptyList()),
            RemotePage("git", "Git", listOf(key("git-x", 1)), hidden = true),
        ),
    )

    private fun TestScope.connectedViewModel(): RemoteDeckViewModel {
        val vm = RemoteDeckViewModel(singleComputer(remote, InMemoryPairingStore()), FakeDesktopDiscovery(listOf(mac)), InMemoryPairingStore(), preferences, feedbackHoldMs = 500)
        vm.state.launchIn(backgroundScope)
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile)
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `folder and back keys navigate on the phone and never press on the desktop`() = runTest(dispatcher) {
        val vm = connectedViewModel()
        vm.onKeyPressed("to-tools")
        advanceUntilIdle()
        assertEquals(listOf("tools"), vm.state.value.folderStack)
        vm.onKeyPressed("to-git")
        advanceUntilIdle()
        assertEquals(listOf("tools", "git"), vm.state.value.folderStack)
        vm.onKeyPressed(DeckNavigation.SYNTHETIC_BACK_KEY_ID) // the phone's own Back key in "git"
        advanceUntilIdle()
        assertEquals(listOf("tools"), vm.state.value.folderStack)
        vm.onKeyPressed("inside") // an ordinary key inside a folder is pressed as usual
        vm.onKeyPressed("tools-back")
        advanceUntilIdle()
        assertTrue(vm.state.value.folderStack.isEmpty())
        assertEquals(listOf("inside"), remote.pressed)
    }

    @Test
    fun `onOpenFolder and onFolderBack - system Back push and pop`() = runTest(dispatcher) {
        val vm = connectedViewModel()
        vm.onOpenFolder("tools")
        vm.onOpenFolder("nope")
        advanceUntilIdle()
        assertEquals(listOf("tools"), vm.state.value.folderStack)
        vm.onFolderBack()
        vm.onFolderBack()
        advanceUntilIdle()
        assertTrue(vm.state.value.folderStack.isEmpty())
        assertTrue(remote.pressed.isEmpty())
    }

    @Test
    fun `page index counts only the swipe pages`() = runTest(dispatcher) {
        val vm = connectedViewModel()
        vm.onPageSelected(5)
        advanceUntilIdle()
        assertEquals(1, vm.state.value.pageIndex) // main, browser: the folders are not pages of the swipe
    }

    @Test
    fun `a new layout clears the folder stack - and a stale stack is never shown`() = runTest(dispatcher) {
        val vm = connectedViewModel()
        vm.onOpenFolder("tools")
        advanceUntilIdle()
        val withoutTools = profile.copy(pages = profile.pages.filterNot { it.id == "tools" })
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", withoutTools)
        advanceUntilIdle()
        assertTrue(vm.state.value.folderStack.isEmpty())
        vm.onOpenFolder("git")
        advanceUntilIdle()
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile.copy(name = "Reloaded"))
        advanceUntilIdle()
        assertTrue(vm.state.value.folderStack.isEmpty())
    }

    @Test
    fun `showPage jumps to the page - clears folders - and opens hidden targets`() = runTest(dispatcher) {
        val vm = connectedViewModel()
        vm.onOpenFolder("tools")
        remote.hints.tryEmit(ShowPageHint("browser", "Safari"))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.pageIndex)
        assertTrue(vm.state.value.folderStack.isEmpty())
        remote.hints.tryEmit(ShowPageHint("git", "Terminal"))
        advanceUntilIdle()
        assertEquals(listOf("git"), vm.state.value.folderStack)
        remote.hints.tryEmit(ShowPageHint("unknown", null))
        advanceUntilIdle()
        assertEquals(listOf("git"), vm.state.value.folderStack)
        assertEquals(1, vm.state.value.pageIndex)
    }

    @Test
    fun `showPage is ignored while following is off or a key is held`() = runTest(dispatcher) {
        val vm = connectedViewModel()
        vm.onFollowFrontmostAppChange(false)
        remote.hints.tryEmit(ShowPageHint("browser", "Safari"))
        advanceUntilIdle()
        assertEquals(0, vm.state.value.pageIndex)

        vm.onFollowFrontmostAppChange(true)
        vm.onDeckTouchChange(true)
        remote.hints.tryEmit(ShowPageHint("browser", "Safari"))
        advanceUntilIdle()
        assertEquals(0, vm.state.value.pageIndex)

        vm.onDeckTouchChange(false)
        remote.hints.tryEmit(ShowPageHint("browser", "Safari"))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.pageIndex)
    }
}
