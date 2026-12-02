package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ComputerStatus
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.testing.FakeDeckRemote
import dev.youdroid.mobideck.testing.FakeDesktopDiscovery
import dev.youdroid.mobideck.testing.InMemoryDeckPreferences
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

/** v1.6: the deck is bound to the active computer; tabs switch it without dropping the others. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteDeckViewModelComputersTest {

    private val dispatcher = StandardTestDispatcher()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-mac")
    private val pc = DesktopEndpoint("192.168.1.30", 7710, "Gaming PC", serverId = "srv-pc")
    private val store = InMemoryPairingStore()
    private val remotes = mutableListOf<FakeDeckRemote>()
    private val connections = ComputerConnections({ FakeDeckRemote().also(remotes::add) }, store)

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.newViewModel() =
        RemoteDeckViewModel(connections, FakeDesktopDiscovery(listOf(mac, pc)), store, InMemoryDeckPreferences(), feedbackHoldMs = 500)
            .also { vm -> vm.state.launchIn(backgroundScope) }

    private fun profile(name: String, pages: Int) = RemoteProfile(name, 2, 2, List(pages) { RemotePage("$name-$it", "Page $it", emptyList()) })

    /** Two computers connected: the Mac (3 pages) first, then the PC (1 page), which is active. */
    private fun TestScope.twoComputers(vm: RemoteDeckViewModel) {
        vm.onConnect(mac)
        remotes[0].mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile("mac", pages = 3))
        vm.onConnect(pc)
        remotes[1].mutableState.value = ConnectionState.Connected(pc, "Gaming PC", profile("pc", pages = 1))
        runCurrent()
    }

    @Test
    fun `the deck shows the active computer and keys go to it`() = runTest(dispatcher) {
        val vm = newViewModel()
        twoComputers(vm)
        val state = vm.state.value
        assertEquals(listOf("Studio Mac", "Gaming PC"), state.computers.map { it.name })
        assertEquals(state.computers[1].id, state.activeComputerId)
        assertEquals("pc", state.connection.profileOrNull()?.name)
        assertTrue(state.showsDeck)

        vm.onKeyPressed("k")
        assertEquals(listOf("k"), remotes[1].pressed)
        assertTrue(remotes[0].pressed.isEmpty())
    }

    @Test
    fun `tapping a tab switches the deck - and each computer keeps its page`() = runTest(dispatcher) {
        val vm = newViewModel()
        twoComputers(vm)
        val (macTab, pcTab) = vm.state.value.computers.map { it.id }

        vm.onSwitchComputer(macTab)
        runCurrent()
        assertEquals(macTab, vm.state.value.activeComputerId)
        assertEquals("mac", vm.state.value.connection.profileOrNull()?.name)
        vm.onPageSelected(2)
        vm.onKeyPressed("m")
        assertEquals(listOf("m"), remotes[0].pressed)

        vm.onSwitchComputer(pcTab)
        runCurrent()
        assertEquals(0, vm.state.value.pageIndex)
        vm.onSwitchComputer(macTab)
        runCurrent()
        assertEquals(2, vm.state.value.pageIndex)
        assertEquals(0, remotes[0].disconnects + remotes[1].disconnects) // switching never drops anyone
    }

    @Test
    fun `adding a computer from the overlay keeps the others and closes the overlay`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        vm.onConnect(mac)
        remotes[0].mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile("mac", 1))
        vm.onAddComputer()
        runCurrent()
        assertTrue(vm.state.value.addingComputer)
        assertEquals(listOf(mac, pc), vm.state.value.discovered) // discovery runs for the overlay

        vm.onConnect(pc)
        runCurrent()
        assertFalse(vm.state.value.addingComputer)
        assertEquals(2, vm.state.value.computers.size)
        assertEquals(ComputerStatus.Connected, vm.state.value.computers[0].status)
        assertEquals(0, remotes[0].disconnects)
    }

    @Test
    fun `a fourth live computer is refused with a message`() = runTest(dispatcher) {
        val vm = newViewModel()
        listOf(mac, pc, DesktopEndpoint("10.0.0.3", 7710, "Laptop", "srv-3")).forEachIndexed { i, endpoint ->
            vm.onConnect(endpoint)
            remotes[i].mutableState.value = ConnectionState.Connected(endpoint, endpoint.name, profile("p$i", 1))
        }
        vm.onAddComputer()
        vm.onConnect(DesktopEndpoint("10.0.0.4", 7710, "NAS", "srv-4"))
        runCurrent()
        assertTrue(vm.state.value.computerLimitReached)
        assertTrue(vm.state.value.addingComputer)
        assertEquals(3, vm.state.value.computers.size)
    }

    @Test
    fun `disconnecting the active tab shows the next one - forgetting also drops the token`() = runTest(dispatcher) {
        store.saveToken(mac, "srv-mac", "tok-mac")
        store.saveToken(pc, "srv-pc", "tok-pc")
        val vm = newViewModel()
        twoComputers(vm)
        val (macTab, pcTab) = vm.state.value.computers.map { it.id }

        vm.onDisconnectComputer(pcTab)
        runCurrent()
        assertEquals(macTab, vm.state.value.activeComputerId)
        assertEquals("tok-pc", store.tokenFor(pc))

        vm.onForgetComputer(macTab)
        runCurrent()
        assertTrue(vm.state.value.computers.isEmpty())
        assertFalse(vm.state.value.showsDeck)
        assertEquals(null, store.tokenFor(mac))
    }

    @Test
    fun `on launch every remembered computer reconnects`() = runTest(dispatcher) {
        store.saveToken(pc, "srv-pc", "tok")
        store.saveToken(mac, "srv-mac", "tok")
        val vm = newViewModel()
        vm.onLocalNetworkReady()
        runCurrent()
        assertEquals(listOf(listOf(mac), listOf(pc)), remotes.map { it.connected })
        assertEquals(vm.state.value.computers.first().id, vm.state.value.activeComputerId)
    }
}
