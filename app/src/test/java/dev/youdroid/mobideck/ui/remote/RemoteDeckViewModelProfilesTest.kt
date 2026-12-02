package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.testing.singleComputer

import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckProfileSummary
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingLinkFlow
import dev.youdroid.mobideck.domain.remote.PairingLinkResult
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.ScriptedPairingRemote
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.pairingLinkFromIntent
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** v1.4 track T6 on the phone: the deck switcher and QR pairing links. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteDeckViewModelProfilesTest {

    private val dispatcher = StandardTestDispatcher()
    private val serverId = "8f1c2d3e-1111-4222-8333-944455556666"
    private val uri = "mobideck://pair?v=1&host=192.168.1.20&port=7710&id=$serverId&name=Studio%20Mac&code=123456"
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = serverId)
    private val profile = RemoteProfile("P", 1, 1, emptyList(), id = "a")
    private val store = InMemoryPairingStore()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.newViewModel(remote: dev.youdroid.mobideck.domain.remote.DeckRemote, flow: PairingLinkFlow = PairingLinkFlow(remote, store)) =
        RemoteDeckViewModel(singleComputer(remote, store), FakeDesktopDiscovery(emptyList()), store, InMemoryDeckPreferences(), feedbackHoldMs = 500, pairingLinkFlow = { flow })
            .also { vm -> vm.state.launchIn(backgroundScope) }

    @Test
    fun `the deck switcher shows only when the desktop advertises profiles`() = runTest(dispatcher) {
        val remote = FakeDeckRemote()
        val vm = newViewModel(remote)
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", profile)
        remote.mutableProfiles.value = DeckProfiles("a", listOf(DeckProfileSummary("a", "A"), DeckProfileSummary("b", "B")))
        advanceUntilIdle()
        assertNull("no feature, no switcher", vm.state.value.profileSwitcher())

        remote.mutableServerFeatures.value = setOf(ServerFeatures.PROFILES)
        advanceUntilIdle()
        val switcher = vm.state.value.profileSwitcher()
        assertNotNull(switcher)
        assertEquals(listOf("a", "b"), switcher!!.profiles.profiles.map { it.id })

        vm.onSelectProfile("b")
        assertEquals(listOf("b"), remote.selectedProfiles)

        remote.mutableState.value = ConnectionState.Reconnecting(mac, "Studio Mac", profile, attempt = 1)
        advanceUntilIdle()
        assertNull("offline: nothing to switch", vm.state.value.profileSwitcher())
        vm.onSelectProfile("a")
        assertEquals(listOf("b"), remote.selectedProfiles)
    }

    @Test
    fun `a pairing link only asks and malformed links are ignored`() = runTest(dispatcher) {
        val remote = FakeDeckRemote()
        val vm = newViewModel(remote)
        vm.onPairingLink("mobideck://pair?v=1&host=192.168.1.20&port=7710&id=nope&name=X&code=123456")
        vm.onPairingLink("https://example.com/?code=123456")
        advanceUntilIdle()
        assertNull(vm.state.value.pairingLink)

        vm.onPairingLink(uri)
        advanceUntilIdle()
        val pending = vm.state.value.pairingLink
        assertNotNull(pending)
        assertEquals(PairingLinkStep.Confirm, pending!!.step)
        assertEquals("Studio Mac", pending.link.serverName)
        assertTrue("nothing happens before the user confirms", remote.connected.isEmpty() && remote.pairedCodes.isEmpty())
        assertTrue("the code never shows up in logs", "123456" !in pending.toString())

        vm.onDismissPairingLink()
        advanceUntilIdle()
        assertNull(vm.state.value.pairingLink)
        assertTrue(remote.connected.isEmpty())
    }

    @Test
    fun `confirming pairs, and the confirmation disappears once paired`() = runTest(dispatcher) {
        val remote = ScriptedPairingRemote(
            onConnect = { ConnectionState.NeedsPairing(it, null) },
            onPair = { endpoint, _ -> ConnectionState.Connected(endpoint.copy(serverId = serverId), "Studio Mac", profile) },
        )
        val vm = newViewModel(remote)
        vm.onPairingLink(uri)
        vm.onConfirmPairingLink()
        advanceUntilIdle()
        assertNull(vm.state.value.pairingLink)
        assertEquals(listOf("123456"), remote.pairedCodes)
        assertTrue(vm.state.value.connection is ConnectionState.Connected)
    }

    @Test
    fun `a failed attempt stays on the confirmation with the reason`() = runTest(dispatcher) {
        val remote = ScriptedPairingRemote(
            onConnect = { ConnectionState.NeedsPairing(it, null) },
            onPair = { endpoint, _ -> ConnectionState.Connected(endpoint.copy(serverId = "00000000-0000-4000-8000-000000000000"), "Evil", profile) },
        )
        val vm = newViewModel(remote)
        vm.onPairingLink(uri)
        vm.onConfirmPairingLink()
        advanceUntilIdle()
        val pending = vm.state.value.pairingLink
        assertEquals(PairingLinkStep.Confirm, pending?.step)
        assertEquals(PairingLinkResult.ServerMismatch, pending?.error)
        assertTrue(vm.state.value.connection is ConnectionState.Idle)
    }

    @Test
    fun `only VIEW intents with a mobideck pair link are taken, never from Recents`() {
        val view = "android.intent.action.VIEW"
        assertEquals(uri, pairingLinkFromIntent(view, uri, launchedFromHistory = false))
        assertNull(pairingLinkFromIntent(view, uri, launchedFromHistory = true))
        assertNull(pairingLinkFromIntent("android.intent.action.MAIN", uri, launchedFromHistory = false))
        assertNull(pairingLinkFromIntent(view, null, launchedFromHistory = false))
        assertNull(pairingLinkFromIntent(view, "mobideck://other?x=1", launchedFromHistory = false))
        assertNull(pairingLinkFromIntent(view, "mobideck://pair?" + "a".repeat(3000), launchedFromHistory = false))
    }
}
