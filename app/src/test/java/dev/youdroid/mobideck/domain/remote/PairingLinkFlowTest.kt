package dev.youdroid.mobideck.domain.remote

import dev.youdroid.mobideck.testing.FakeDeckRemote
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A [DeckRemote] whose connect / pair move the state as a desktop would (synchronously). */
class ScriptedPairingRemote(
    private val fake: FakeDeckRemote = FakeDeckRemote(),
    private val onConnect: (DesktopEndpoint) -> ConnectionState? = { null },
    private val onPair: (DesktopEndpoint, String) -> ConnectionState? = { _, _ -> null },
) : DeckRemote by fake {
    val connected get() = fake.connected
    val pairedCodes get() = fake.pairedCodes
    val disconnects get() = fake.disconnects
    private var current: DesktopEndpoint? = null

    override fun connect(endpoint: DesktopEndpoint) {
        fake.connect(endpoint)
        current = endpoint
        onConnect(endpoint)?.let { fake.mutableState.value = it }
    }

    override fun pair(code: String) {
        fake.pair(code)
        val endpoint = current ?: return
        onPair(endpoint, code)?.let { fake.mutableState.value = it }
    }

    override fun disconnect() = fake.disconnect()
}

@OptIn(ExperimentalCoroutinesApi::class)
class PairingLinkFlowTest {
    private val serverId = "8f1c2d3e-1111-4222-8333-944455556666"
    private val link = PairingLink(listOf("10.0.0.9", "192.168.1.20"), 7710, serverId, "Studio Mac", "123456")
    private val profile = RemoteProfile("P", 1, 1, emptyList())

    private fun connected(endpoint: DesktopEndpoint, id: String) =
        ConnectionState.Connected(endpoint.copy(serverId = id), "Studio Mac", profile)

    @Test
    fun `pairs with the code after the user confirmed, keeping the token`() = runTest {
        val store = InMemoryPairingStore()
        val remote = ScriptedPairingRemote(
            onConnect = { ConnectionState.NeedsPairing(it, null) },
            onPair = { endpoint, _ ->
                store.saveToken(endpoint, serverId, "token-1")
                connected(endpoint, serverId)
            },
        )
        val result = PairingLinkFlow(remote, store).pair(link)
        assertEquals(PairingLinkResult.Paired, result)
        assertEquals(listOf("123456"), remote.pairedCodes)
        assertEquals("10.0.0.9", remote.connected.single().host)
        assertEquals("token-1", store.tokenFor(DesktopEndpoint("10.0.0.9", 7710, "x", serverId)))
    }

    @Test
    fun `never sends the stored token of the link's server id to the link's address`() = runTest {
        val store = InMemoryPairingStore()
        store.saveToken(DesktopEndpoint("192.168.1.50", 7710, "Real Mac"), serverId, "real-token")
        val remote = ScriptedPairingRemote(onConnect = { endpoint ->
            // What the real remote would look up for this endpoint.
            assertNull("connect uses no server id", endpoint.serverId)
            assertNull(store.tokenFor(endpoint))
            ConnectionState.NeedsPairing(endpoint, null)
        })
        PairingLinkFlow(remote, store, stepTimeoutMs = 50).pair(link)
        assertTrue(remote.connected.all { it.serverId == null })
    }

    @Test
    fun `tries the hosts in order and skips unreachable ones`() = runTest {
        val store = InMemoryPairingStore()
        val remote = ScriptedPairingRemote(
            onConnect = { endpoint ->
                if (endpoint.host == "10.0.0.9") ConnectionState.Failed(endpoint, ConnectionFailure.Unreachable)
                else ConnectionState.NeedsPairing(endpoint, null)
            },
            onPair = { endpoint, _ -> connected(endpoint, serverId) },
        )
        assertEquals(PairingLinkResult.Paired, PairingLinkFlow(remote, store).pair(link))
        assertEquals(listOf("10.0.0.9", "192.168.1.20"), remote.connected.map { it.host })
    }

    @Test
    fun `a different desktop answering is dropped and its fresh token forgotten`() = runTest {
        val store = InMemoryPairingStore()
        val other = "00000000-0000-4000-8000-000000000000"
        val remote = ScriptedPairingRemote(
            onConnect = { ConnectionState.NeedsPairing(it, null) },
            onPair = { endpoint, _ ->
                store.saveToken(endpoint, other, "attacker-token")
                connected(endpoint, other)
            },
        )
        assertEquals(PairingLinkResult.ServerMismatch, PairingLinkFlow(remote, store).pair(link))
        assertNull(store.tokenFor(DesktopEndpoint("10.0.0.9", 7710, "x", other)))
        assertTrue(remote.disconnects >= 2)
        assertTrue(remote.state.value is ConnectionState.Idle)
    }

    @Test
    fun `an already paired desktop at the address that is not the link's is dropped but keeps its token`() = runTest {
        val store = InMemoryPairingStore()
        val other = "00000000-0000-4000-8000-000000000000"
        store.saveToken(DesktopEndpoint("10.0.0.9", 7710, "Old"), other, "old-token")
        val remote = ScriptedPairingRemote(onConnect = { connected(it, other) })
        assertEquals(PairingLinkResult.ServerMismatch, PairingLinkFlow(remote, store).pair(link))
        assertTrue(remote.pairedCodes.isEmpty())
        assertEquals("old-token", store.tokenFor(DesktopEndpoint("10.0.0.9", 7710, "x", other)))
    }

    @Test
    fun `a refused code is reported`() = runTest {
        val remote = ScriptedPairingRemote(
            onConnect = { ConnectionState.NeedsPairing(it, null) },
            onPair = { endpoint, _ -> ConnectionState.NeedsPairing(endpoint, PairingProblem.WrongCode) },
        )
        assertEquals(PairingLinkResult.Refused(PairingProblem.WrongCode), PairingLinkFlow(remote, InMemoryPairingStore()).pair(link))
    }

    @Test
    fun `nothing answering ends as unreachable after the step timeouts`() = runTest {
        val remote = ScriptedPairingRemote()
        assertEquals(PairingLinkResult.Unreachable, PairingLinkFlow(remote, InMemoryPairingStore()).pair(link))
        assertEquals(2, remote.connected.size)
        assertTrue(remote.state.value is ConnectionState.Idle)
    }

    @Test
    fun `an incompatible desktop stops the attempt`() = runTest {
        val remote = ScriptedPairingRemote(onConnect = { ConnectionState.Failed(it, ConnectionFailure.UnsupportedVersion) })
        assertEquals(
            PairingLinkResult.Failed(ConnectionFailure.UnsupportedVersion),
            PairingLinkFlow(remote, InMemoryPairingStore()).pair(link),
        )
        assertEquals(1, remote.connected.size)
    }
}
