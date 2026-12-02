package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.testing.singleComputer

import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.domain.remote.activeGestures
import dev.youdroid.mobideck.testing.FakeDeckRemote
import dev.youdroid.mobideck.testing.FakeDesktopDiscovery
import dev.youdroid.mobideck.testing.InMemoryDeckPreferences
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test

/** v1.4 (T2): hold / double-tap from the key grid to the desktop, and their feedback. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteDeckViewModelGesturesTest {

    private val dispatcher = StandardTestDispatcher()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-1")
    private val remote = FakeDeckRemote()
    private val scene = RemoteKey("scene", 0, "Scene", null, null, null, gestures = setOf(KeyGesture.Hold, KeyGesture.Double))
    private val play = RemoteKey("play", 1, "Play", null, null, null)
    private val profile = RemoteProfile("P", 2, 1, listOf(RemotePage("main", "Main", listOf(scene, play))))

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.newViewModel() =
        RemoteDeckViewModel(singleComputer(remote, InMemoryPairingStore()), FakeDesktopDiscovery(listOf(mac)), InMemoryPairingStore(), InMemoryDeckPreferences(), feedbackHoldMs = 500)
            .also { vm -> vm.state.launchIn(backgroundScope) }

    private fun connect() {
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile)
        remote.mutableServerFeatures.value = setOf(ServerFeatures.GESTURES)
    }

    @Test
    fun `a hold is sent with its gesture and the key shows pending - then the desktop's answer`() = runTest(dispatcher) {
        val vm = newViewModel()
        connect()
        vm.onKeyGesture("scene", KeyGesture.Hold)
        advanceUntilIdle()
        assertEquals(listOf("scene" to KeyGesture.Hold), remote.gesturePresses)
        assertEquals(KeyFeedback.Pending, vm.state.value.keyFeedback["scene"])

        remote.results.tryEmit(PressResult("scene", ok = true, message = null))
        advanceTimeBy(100)
        assertEquals(KeyFeedback.Success, vm.state.value.keyFeedback["scene"])
        advanceUntilIdle()
        assertNull(vm.state.value.keyFeedback["scene"])
    }

    @Test
    fun `a refused double-tap shows the desktop's message`() = runTest(dispatcher) {
        val vm = newViewModel()
        connect()
        vm.onKeyGesture("scene", KeyGesture.Double)
        advanceUntilIdle() // the ViewModel is now collecting results
        remote.results.tryEmit(PressResult("scene", ok = false, message = "This key has no double-tap action"))
        advanceTimeBy(100)
        assertEquals(KeyFeedback.Failure, vm.state.value.keyFeedback["scene"])
        assertEquals("This key has no double-tap action", vm.state.value.pressError)
        assertEquals(listOf("scene" to KeyGesture.Double), remote.gesturePresses)
    }

    @Test
    fun `a tap from the gesture detector is an ordinary press - no gesture on the wire`() = runTest(dispatcher) {
        val vm = newViewModel()
        connect()
        vm.onKeyGesture("scene", KeyGesture.Tap)
        vm.onKeyPressed("play")
        assertEquals(listOf("scene" to KeyGesture.Tap, "play" to KeyGesture.Tap), remote.gesturePresses)
    }

    @Test
    fun `nothing is sent while not connected - and a new gesture clears the last error`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onKeyGesture("scene", KeyGesture.Hold)
        assertTrue(remote.gesturePresses.isEmpty())

        connect()
        vm.onKeyGesture("scene", KeyGesture.Double)
        advanceUntilIdle()
        remote.results.tryEmit(PressResult("scene", ok = false, message = "nope"))
        advanceTimeBy(100)
        assertEquals("nope", vm.state.value.pressError)
        vm.onKeyGesture("scene", KeyGesture.Hold)
        advanceUntilIdle()
        assertNull(vm.state.value.pressError)
    }

    @Test
    fun `the UI state carries what the grid needs to decide which keys detect gestures`() = runTest(dispatcher) {
        val vm = newViewModel()
        connect()
        advanceUntilIdle()
        val features = vm.state.value.serverFeatures
        assertEquals(setOf(KeyGesture.Hold, KeyGesture.Double), scene.activeGestures(features))
        assertTrue(play.activeGestures(features).isEmpty())

        remote.mutableServerFeatures.value = emptySet() // an older desktop: every press is a tap
        advanceUntilIdle()
        assertTrue(scene.activeGestures(vm.state.value.serverFeatures).isEmpty())
    }
}
