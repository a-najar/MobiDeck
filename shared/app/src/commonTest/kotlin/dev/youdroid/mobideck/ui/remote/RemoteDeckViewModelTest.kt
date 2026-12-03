package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.testing.singleComputer

import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.DiscoveryState
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.testing.FakeDeckRemote
import dev.youdroid.mobideck.testing.FakeDesktopDiscovery
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteDeckViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-1")
    private val remote = FakeDeckRemote()
    private val discovery = FakeDesktopDiscovery(listOf(mac))
    private val store = InMemoryPairingStore()
    private val preferences = dev.youdroid.mobideck.testing.InMemoryDeckPreferences()

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.newViewModel() = RemoteDeckViewModel(singleComputer(remote, store), discovery, store, preferences, feedbackHoldMs = 500)
        .also { vm -> vm.state.launchIn(backgroundScope) } // keep the WhileSubscribed state hot

    @Test
    fun `slides are forwarded only while connected`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onSlide("strip:volume", 0.5f)
        assertTrue(remote.slides.isEmpty())

        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", RemoteProfile("P", 1, 1, emptyList()))
        vm.onSlide("strip:volume", 0.5f)
        assertEquals(listOf("strip:volume" to 0.5f), remote.slides)
    }

    @Test
    fun `strip position comes from preferences and changes are saved`() = runTest(dispatcher) {
        val vm = newViewModel()
        advanceUntilIdle()
        assertEquals(dev.youdroid.mobideck.domain.remote.StripPosition.Bottom, vm.state.value.stripPosition)
        vm.onStripPositionChange(dev.youdroid.mobideck.domain.remote.StripPosition.Top)
        advanceUntilIdle()
        assertEquals(dev.youdroid.mobideck.domain.remote.StripPosition.Top, preferences.stripPosition.value)
        assertEquals(dev.youdroid.mobideck.domain.remote.StripPosition.Top, vm.state.value.stripPosition)
    }

    @Test
    fun `haptic settings are read from and saved to preferences`() = runTest(dispatcher) {
        val vm = newViewModel()
        advanceUntilIdle()
        assertEquals(dev.youdroid.mobideck.domain.remote.HapticStrength.Medium, vm.state.value.hapticStrength)
        vm.onHapticStrengthChange(dev.youdroid.mobideck.domain.remote.HapticStrength.Strong)
        vm.onReleaseClickChange(false)
        advanceUntilIdle()
        assertEquals(dev.youdroid.mobideck.domain.remote.HapticStrength.Strong, preferences.hapticStrength.value)
        assertEquals(dev.youdroid.mobideck.domain.remote.HapticStrength.Strong, vm.state.value.hapticStrength)
        assertEquals(false, vm.state.value.releaseClick)
    }

    @Test
    fun `verified key images flow through to the UI state`() = runTest(dispatcher) {
        val vm = newViewModel()
        val png = byteArrayOf(1, 2, 3)
        remote.images.value = mapOf("h" to png)
        advanceUntilIdle()
        assertEquals(mapOf("h" to png), vm.state.value.keyImages)
    }

    @Test
    fun `nothing touches the network before local-network access is ready`() = runTest(dispatcher) {
        store.saveToken(mac, "srv-1", "token")
        newViewModel()
        advanceUntilIdle()
        assertEquals(0, discovery.activeCollectors)
        assertTrue(remote.connected.isEmpty())
    }

    @Test
    fun `when ready it discovers and reconnects to the last paired desktop`() = runTest(dispatcher) {
        store.saveToken(mac, "srv-1", "token")
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        advanceUntilIdle()
        assertEquals(listOf(mac), remote.connected)
        assertEquals(listOf(mac), vm.state.value.discovered)
    }

    @Test
    fun `local network ready twice - a grant from Pair plus the route's effect - is the same as once`() = runTest(dispatcher) {
        // What one call does, with fakes of its own.
        val onceRemote = FakeDeckRemote()
        val onceDiscovery = FakeDesktopDiscovery(listOf(mac))
        val onceStore = InMemoryPairingStore().apply { saveToken(mac, "srv-1", "token") }
        val once = RemoteDeckViewModel(singleComputer(onceRemote, onceStore), onceDiscovery, onceStore, dev.youdroid.mobideck.testing.InMemoryDeckPreferences(), feedbackHoldMs = 500)
        once.state.launchIn(backgroundScope)
        once.onLocalNetworkReady()
        advanceUntilIdle()

        store.saveToken(mac, "srv-1", "token")
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        vm.onLocalNetworkReady()
        advanceUntilIdle()
        assertEquals(onceDiscovery.browsesStarted, discovery.browsesStarted)
        assertEquals(onceDiscovery.activeCollectors, discovery.activeCollectors)
        assertEquals(listOf(mac), onceRemote.connected)
        assertEquals(onceRemote.connected, remote.connected, "reconnected once")
    }

    @Test
    fun `does not auto-connect to a desktop it has no token for`() = runTest(dispatcher) {
        store.rememberServer(mac, "srv-1")
        newViewModel().onLocalNetworkReady()
        advanceUntilIdle()
        assertTrue(remote.connected.isEmpty())
    }

    @Test
    fun `discovery stops while connected and resumes after disconnect`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        runCurrent()
        assertEquals(1, discovery.activeCollectors)

        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile(pages = 1))
        runCurrent()
        assertEquals(0, discovery.activeCollectors)

        vm.onDisconnect()
        runCurrent()
        assertEquals(1, discovery.activeCollectors)
    }

    @Test
    fun `a local network refused by the OS blocks until a browse works again`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        runCurrent()
        assertEquals(listOf(mac), vm.state.value.discovered)

        discovery.state.value = DiscoveryState.LocalNetworkDenied
        runCurrent()
        assertTrue(vm.state.value.localNetworkBlocked)
        assertTrue(vm.state.value.discovered.isEmpty())

        discovery.state.value = DiscoveryState.Browsing(listOf(mac))
        runCurrent()
        assertFalse(vm.state.value.localNetworkBlocked)
        assertEquals(listOf(mac), vm.state.value.discovered)
    }

    @Test
    fun `retrying the local network browses again only while blocked`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        runCurrent()
        val browses = discovery.browsesStarted
        vm.onRetryLocalNetwork()
        runCurrent()
        assertEquals(browses, discovery.browsesStarted) // not blocked: nothing to retry

        discovery.state.value = DiscoveryState.LocalNetworkDenied
        runCurrent()
        vm.onRetryLocalNetwork()
        runCurrent()
        assertEquals(browses + 1, discovery.browsesStarted)
        assertEquals(1, discovery.activeCollectors)
        assertTrue(vm.state.value.localNetworkBlocked) // stays until the new browse reports results
    }

    @Test
    fun `a refusal is cleared when discovery stops so it never hides a connected deck`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        discovery.state.value = DiscoveryState.LocalNetworkDenied
        runCurrent()
        assertTrue(vm.state.value.explainsLocalNetworkBlock)

        // e.g. a remembered computer reached over a VPN address that Local Network privacy doesn't cover
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile(pages = 1))
        runCurrent()

        assertEquals(0, discovery.activeCollectors)
        assertFalse(vm.state.value.localNetworkBlocked)
        assertFalse(vm.state.value.explainsLocalNetworkBlock)
    }

    @Test
    fun `retrying on resume does not start a browse that is not wanted`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        discovery.state.value = DiscoveryState.LocalNetworkDenied
        runCurrent()
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile(pages = 1))
        runCurrent()
        val browses = discovery.browsesStarted

        vm.onRetryLocalNetwork()
        runCurrent()

        assertEquals(browses, discovery.browsesStarted)
        assertEquals(0, discovery.activeCollectors)
    }

    @Test
    fun `enter an address instead hides the explainer until a browse works again`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        discovery.state.value = DiscoveryState.LocalNetworkDenied
        runCurrent()

        vm.onDismissLocalNetworkBlock()
        runCurrent()
        assertTrue(vm.state.value.localNetworkBlocked)
        assertFalse(vm.state.value.explainsLocalNetworkBlock)

        discovery.state.value = DiscoveryState.Browsing(listOf(mac))
        runCurrent()
        assertFalse(vm.state.value.localNetworkBlockDismissed)
    }

    @Test
    fun `a pairing link waiting for confirmation shows over the refusal explainer`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        discovery.state.value = DiscoveryState.LocalNetworkDenied
        runCurrent()

        vm.onPairingLink("mobideck://pair?v=1&host=192.168.1.20&port=7710&id=063ea37b-0e6b-4cc6-8d43-eba1be2ad971&name=Mac&code=000000")
        runCurrent()

        assertTrue(vm.state.value.pairingLink != null)
        assertFalse(vm.state.value.explainsLocalNetworkBlock)
    }

    @Test
    fun `pairing code keeps digits only and submits itself at six`() = runTest(dispatcher) {
        val vm = newViewModel()
        remote.mutableState.value = ConnectionState.NeedsPairing(mac, problem = null)
        vm.onPairingCodeChange("12a3")
        runCurrent()
        assertEquals("123", vm.state.value.pairingCode)
        assertTrue(remote.pairedCodes.isEmpty())

        vm.onPairingCodeChange("123 4567")
        runCurrent()
        assertEquals(listOf("123456"), remote.pairedCodes)
        assertEquals("", vm.state.value.pairingCode)
    }

    @Test
    fun `invalid manual address is flagged and not dialled`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onManualAddressChange("ws://nope")
        vm.onConnectManual()
        runCurrent()
        assertTrue(vm.state.value.manualAddressInvalid)
        assertTrue(remote.connected.isEmpty())

        vm.onManualAddressChange("10.0.0.5")
        vm.onConnectManual()
        assertEquals("10.0.0.5", remote.connected.single().host)
    }

    @Test
    fun `key press shows pending - then the result - then clears after the hold`() = runTest(dispatcher) {
        val vm = newViewModel()
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile(pages = 1))
        runCurrent()

        vm.onKeyPressed("mute")
        runCurrent()
        assertEquals(listOf("mute"), remote.pressed)
        assertEquals(KeyFeedback.Pending, vm.state.value.keyFeedback["mute"])

        remote.results.emit(PressResult("mute", ok = false, message = "Not available on this computer"))
        runCurrent()
        assertEquals(KeyFeedback.Failure, vm.state.value.keyFeedback["mute"])
        assertEquals("Not available on this computer", vm.state.value.pressError)

        advanceTimeBy(501)
        runCurrent()
        assertTrue(vm.state.value.keyFeedback.isEmpty())
    }

    @Test
    fun `presses are ignored while reconnecting`() = runTest(dispatcher) {
        val vm = newViewModel()
        remote.mutableState.value = ConnectionState.Reconnecting(mac, "Studio Mac", profile(pages = 1), attempt = 1)
        runCurrent()
        vm.onKeyPressed("mute")
        assertTrue(remote.pressed.isEmpty())
    }

    @Test
    fun `page index is clamped when the profile shrinks`() = runTest(dispatcher) {
        val vm = newViewModel()
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile(pages = 3))
        vm.onPageSelected(2)
        runCurrent()
        assertEquals(2, vm.state.value.pageIndex)

        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile(pages = 1))
        runCurrent()
        assertEquals(0, vm.state.value.pageIndex)
    }

    private fun profile(pages: Int) = RemoteProfile(
        name = "P",
        columns = 3,
        rows = 2,
        pages = List(pages) { RemotePage("p$it", "Page $it", emptyList()) },
    )
}
