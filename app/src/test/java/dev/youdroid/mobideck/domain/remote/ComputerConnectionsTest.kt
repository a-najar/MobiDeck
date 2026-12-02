package dev.youdroid.mobideck.domain.remote

import dev.youdroid.mobideck.testing.FakeDeckRemote
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputerConnectionsTest {

    private val store = InMemoryPairingStore()
    private val remotes = mutableListOf<FakeDeckRemote>()
    private val connections = ComputerConnections({ FakeDeckRemote().also(remotes::add) }, store)

    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-mac")
    private val pc = DesktopEndpoint("192.168.1.30", 7710, "Gaming PC", serverId = "srv-pc")
    private val laptop = DesktopEndpoint("192.168.1.40", 7710, "Laptop", serverId = "srv-laptop")
    private val nas = DesktopEndpoint("192.168.1.50", 7710, "NAS", serverId = "srv-nas")
    private val profile = RemoteProfile("P", 1, 1, emptyList())

    private fun FakeDeckRemote.connectedTo(endpoint: DesktopEndpoint) {
        mutableState.value = ConnectionState.Connected(endpoint, endpoint.name, profile)
    }

    @Test
    fun `adding a computer keeps the others connected and makes it active`() {
        val first = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].connectedTo(mac)
        val second = (connections.connect(pc) as ConnectOutcome.Started).computerId

        assertEquals(2, remotes.size)
        assertEquals(listOf(mac), remotes[0].connected)
        assertEquals(listOf(pc), remotes[1].connected)
        assertEquals(0, remotes[0].disconnects)
        assertEquals(second, connections.activeSession.value?.id)
        assertTrue(first != second)
    }

    @Test
    fun `connecting to a computer that has a tab switches to it instead of dialling again`() {
        val first = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].connectedTo(mac)
        connections.connect(pc)

        val again = connections.connect(mac.copy(host = "10.0.0.9")) // same server id, new address
        assertEquals(ConnectOutcome.Started(first), again)
        assertEquals(first, connections.activeSession.value?.id)
        assertEquals(1, remotes[0].connected.size)
    }

    @Test
    fun `switching changes what the active remote shows and where presses go`() {
        val first = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].connectedTo(mac)
        connections.connect(pc)
        remotes[1].connectedTo(pc)
        val active = connections.active

        assertEquals("Gaming PC", (active.state.value as ConnectionState.Connected).serverName)
        active.press("k")
        assertEquals(listOf("k"), remotes[1].pressed)

        connections.switchTo(first)
        assertEquals("Studio Mac", (active.state.value as ConnectionState.Connected).serverName)
        active.press("k2")
        assertEquals(listOf("k2"), remotes[0].pressed)
        assertEquals(listOf("k"), remotes[1].pressed)
    }

    @Test
    fun `the active remote's flows follow a switch`() = runTest {
        val first = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].connectedTo(mac)
        connections.connect(pc)
        remotes[1].connectedTo(pc)
        remotes[0].mutableServerFeatures.value = setOf("relay")

        assertEquals(emptySet<String>(), connections.active.serverFeatures.first())
        connections.switchTo(first)
        assertEquals(setOf("relay"), connections.active.serverFeatures.first())
    }

    @Test
    fun `at most three computers, and a fourth is refused while all are live`() {
        listOf(mac, pc, laptop).forEachIndexed { i, endpoint ->
            connections.connect(endpoint)
            remotes[i].connectedTo(endpoint)
        }
        assertEquals(ConnectOutcome.Full, connections.connect(nas))
        assertEquals(3, connections.sessions.value.size)
        assertEquals(3, remotes.size)
    }

    @Test
    fun `when full, the least recently used offline tab makes room`() {
        val ids = listOf(mac, pc, laptop).mapIndexed { i, endpoint ->
            (connections.connect(endpoint) as ConnectOutcome.Started).computerId.also { remotes[i].connectedTo(endpoint) }
        }
        remotes[0].mutableState.value = ConnectionState.Failed(mac, ConnectionFailure.Unreachable)

        val outcome = connections.connect(nas)
        assertTrue(outcome is ConnectOutcome.Started)
        assertEquals(listOf(ids[1], ids[2], (outcome as ConnectOutcome.Started).computerId), connections.sessions.value.map { it.id })
    }

    @Test
    fun `disconnect removes the tab, keeps the pairing, and the most recent tab takes over`() {
        store.saveToken(mac, "srv-mac", "tok")
        val first = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].connectedTo(mac)
        val second = (connections.connect(pc) as ConnectOutcome.Started).computerId

        connections.disconnect(second)
        assertEquals(1, remotes[1].disconnects)
        assertEquals(listOf(first), connections.sessions.value.map { it.id })
        assertEquals(first, connections.activeSession.value?.id)

        connections.disconnect(first)
        assertEquals("tok", store.tokenFor(mac))
        assertNull(connections.activeSession.value)
        assertEquals(ConnectionState.Idle, connections.active.state.value)
    }

    @Test
    fun `forget removes the tab and the token and the remembered computer`() {
        store.saveToken(mac, "srv-mac", "tok")
        val id = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].connectedTo(mac)

        connections.forget(id)
        assertNull(store.tokenFor(mac))
        assertTrue(store.rememberedComputers().isEmpty())
        assertTrue(connections.sessions.value.isEmpty())
    }

    @Test
    fun `on start every remembered computer with a token reconnects, up to three, most recent active`() {
        listOf(nas, laptop, pc, mac).forEach { store.saveToken(it, checkNotNull(it.serverId), "tok") } // mac is the most recent
        store.rememberServer(DesktopEndpoint("10.0.0.2", 7710, "No token"), "srv-untrusted")

        connections.reconnectRemembered()
        assertEquals(listOf(listOf(mac), listOf(pc), listOf(laptop)), remotes.map { it.connected })
        assertSame(remotes[0], connections.activeSession.value?.remote)
    }

    @Test
    fun `tabs summarise name, status and relay capability`() = runTest {
        connections.connect(mac)
        remotes[0].connectedTo(mac)
        remotes[0].mutableServerFeatures.value = setOf(ServerFeatures.RELAY)
        connections.connect(pc) // still dialling

        val tabs = connections.computers.first()
        assertEquals(listOf("Studio Mac", "Gaming PC"), tabs.map { it.name })
        assertEquals(listOf(ComputerStatus.Connected, ComputerStatus.Offline), tabs.map { it.status })
        assertEquals(listOf(true, false), tabs.map { it.canRelay })
    }

    @Test
    fun `switching away from a streaming computer tells it to stop`() {
        val first = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].connectedTo(mac)
        connections.switchTo(first)
        connections.active.setCameraStreaming(true, CameraFacing.Front)
        connections.connect(pc)

        assertEquals(listOf("streaming front", "stopped front"), remotes[0].cameraStatuses.toList())
        assertTrue(remotes[1].cameraStatuses.isEmpty())
    }

    @Test
    fun `a QR pairing gets a fresh tab without touching the others, and drops an old tab of the same computer`() {
        val old = (connections.connect(mac) as ConnectOutcome.Started).computerId
        remotes[0].mutableState.value = ConnectionState.NeedsPairing(mac, PairingProblem.PairingRevoked)
        val fresh = checkNotNull(connections.open())
        assertTrue(fresh.id != old)
        assertSame(fresh, connections.activeSession.value)

        fresh.remote.connect(mac.copy(serverId = null))
        (fresh.remote as FakeDeckRemote).connectedTo(mac)
        connections.dropDuplicatesOf(fresh.id, "srv-mac")
        assertEquals(listOf(fresh.id), connections.sessions.value.map { it.id })
    }
}
