package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.testing.singleComputer

import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckProfileSummary
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyModifier
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.PointerButton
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteDeckViewModelV14Test {

    private val dispatcher = StandardTestDispatcher()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-1")
    private val remote = FakeDeckRemote()
    private val preferences = InMemoryDeckPreferences()

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.newViewModel() =
        RemoteDeckViewModel(singleComputer(remote, InMemoryPairingStore()), FakeDesktopDiscovery(listOf(mac)), InMemoryPairingStore(), preferences, feedbackHoldMs = 500)
            .also { vm -> vm.state.launchIn(backgroundScope) }

    private fun connect() {
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", RemoteProfile("P", 1, 1, emptyList()))
    }

    @Test
    fun `v1_4 remote data reaches the UI state`() = runTest(dispatcher) {
        val vm = newViewModel()
        remote.mutableServerFeatures.value = setOf("gestures")
        remote.mutableKeyStates.value = mapOf("cpu" to KeyStateOverride("cpu", caption = "5%"))
        remote.mutableProfiles.value = DeckProfiles("a", listOf(DeckProfileSummary("a", "A")))
        advanceUntilIdle()
        val state = vm.state.value
        assertEquals(setOf("gestures"), state.serverFeatures)
        assertEquals("5%", state.keyStates.getValue("cpu").caption)
        assertEquals("a", state.profiles?.activeId)
        assertTrue(state.followFrontmostApp)
        assertTrue(state.folderStack.isEmpty())
    }

    @Test
    fun `follow-app preference is read and saved`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onFollowFrontmostAppChange(false)
        advanceUntilIdle()
        assertFalse(preferences.followFrontmostApp.value)
        assertFalse(vm.state.value.followFrontmostApp)
    }

    @Test
    fun `gestures - profile selection and remote input are forwarded`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onKeyGesture("k", KeyGesture.Hold) // not connected: ignored
        vm.onSelectProfile("code")
        assertTrue(remote.gesturePresses.isEmpty() && remote.selectedProfiles.isEmpty())

        connect()
        vm.onKeyGesture("k", KeyGesture.Hold)
        vm.onKeyGesture("k", KeyGesture.Tap)
        vm.onSelectProfile("code")
        vm.onPointerMove(1f, 2f)
        vm.onScroll(0f, -3f)
        vm.onClick(PointerButton.Left, ClickState.Up)
        vm.onTypeText("hi")
        vm.onTypeKey("enter", setOf(KeyModifier.Cmd))
        assertEquals(listOf("k" to KeyGesture.Hold, "k" to KeyGesture.Tap), remote.gesturePresses)
        assertEquals(listOf("code"), remote.selectedProfiles)
        assertEquals(listOf("pointer 1.0,2.0", "scroll 0.0,-3.0", "click Left Up", "text hi", "key Cmd+enter"), remote.inputs)
    }

    @Test
    fun `showPage hints are collected without crashing - handled by track T3`() = runTest(dispatcher) {
        val vm = newViewModel()
        connect()
        remote.hints.tryEmit(ShowPageHint("main", "Safari"))
        advanceUntilIdle()
        assertEquals(0, vm.state.value.pageIndex)
    }
}
