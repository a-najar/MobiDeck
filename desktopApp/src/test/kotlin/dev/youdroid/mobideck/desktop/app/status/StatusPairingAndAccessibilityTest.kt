package dev.youdroid.mobideck.desktop.app.status

import dev.youdroid.mobideck.desktop.app.companion.accessibilityWarning
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import dev.youdroid.mobideck.desktop.server.pairing.qr.QrCodeEncoder
import dev.youdroid.mobideck.desktop.server.pairing.qr.QrCodes
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.protocol.parsePairingUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** SETTINGS: the real pairing QR, the no-mDNS fallback and D3 (the responsible app in the banner). */
@OptIn(ExperimentalCoroutinesApi::class)
class StatusPairingAndAccessibilityTest {
    private val accessibility = MutableStateFlow(AccessibilityState(AccessibilityGrant.NotGranted, "Terminal"))
    private var lanCalls = 0

    private fun TestScope.viewModel(api: FakeCompanionApi, lan: List<String> = listOf("192.168.1.30")) = StatusViewModel(
        api,
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        QrCodeEncoder,
        accessibility,
        lanAddresses = {
            lanCalls++
            lan
        },
    )

    @Test
    fun `the QR is the real symbol of the pairing link`() = runTest {
        val api = FakeCompanionApi(serverName = "Studio Mac")
        val vm = viewModel(api)
        vm.start()
        api.discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))

        val link = assertNotNull(vm.state.value.pairingLink)
        assertEquals(QrCodes.encode(link).matrix, vm.state.value.pairingQr)
        assertEquals(listOf("192.168.1.20"), parsePairingUri(link)!!.hosts)
    }

    @Test
    fun `without mDNS the QR and the address list use this computer's own addresses`() = runTest {
        val api = FakeCompanionApi(serverName = "Studio Mac")
        val vm = viewModel(api)
        assertEquals(0, lanCalls, "nothing is looked up while stopped")
        vm.start()
        api.discovery.value = DiscoveryStatus.Failed("macOS is blocking MobiDeck from the local network.")

        val state = vm.state.value
        assertEquals(listOf("192.168.1.30"), parsePairingUri(assertNotNull(state.pairingLink))!!.hosts)
        assertNotNull(state.pairingQr)
        assertEquals(listOf("192.168.1.30:7711"), state.addresses)
        assertNotNull(state.discoveryWarning, "the warning that sends people to the QR still shows")

        api.discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))
        assertEquals(listOf("192.168.1.20:7711"), vm.state.value.addresses)

        vm.stop()
        assertNull(vm.state.value.pairingLink)
    }

    @Test
    fun `QR modules are whole pixels, centred, with the quiet zone`() {
        // 264 px (132 dp at 2x), version 6: 41 modules + 8 quiet = 49 cells → 5 px each, 19 px spare.
        assertEquals(QrLayout(cell = 5f, origin = 9f + 4 * 5f), qrLayout(264f, 41))
        assertEquals(QrLayout(cell = 1f, origin = 4f), qrLayout(10f, 41), "never below one pixel")
    }

    @Test
    fun `pairing hosts prefer the advertised addresses`() {
        assertEquals(listOf("10.0.0.2"), pairingHosts(DiscoveryStatus.Advertising("x", listOf("10.0.0.2")), listOf("10.0.0.9")))
        assertEquals(emptyList(), pairingHosts(DiscoveryStatus.Advertising("x", emptyList()), listOf("10.0.0.9")))
        assertEquals(listOf("10.0.0.9"), pairingHosts(DiscoveryStatus.Failed("blocked"), listOf("10.0.0.9")))
        assertEquals(listOf("10.0.0.9"), pairingHosts(DiscoveryStatus.Starting, listOf("10.0.0.9")))
        val running = ServerStatus.Running(7711, "0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d", "Studio Mac")
        assertNull(pairingLink(running, "123456", DiscoveryStatus.Failed("blocked")), "no addresses at all: no link")
    }

    @Test
    fun `the blocked banner names the responsible app and goes once access is granted`() = runTest {
        val api = FakeCompanionApi()
        val vm = viewModel(api)
        api.accessibilityBlocked.value = true
        assertEquals(accessibilityWarning(true, "Terminal"), vm.state.value.accessibilityWarning)
        assertEquals(
            "macOS blocked a key or remote input. Turn on “Terminal” in System Settings › Privacy & Security › Accessibility, then quit and reopen Terminal.",
            vm.state.value.accessibilityWarning,
        )

        accessibility.value = AccessibilityState(AccessibilityGrant.Granted, "Terminal")
        assertNull(vm.state.value.accessibilityWarning)
    }

    @Test
    fun `without the settings port the banner keeps the default name`() = runTest {
        val api = FakeCompanionApi()
        val vm = StatusViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        api.accessibilityBlocked.value = true
        assertEquals(accessibilityWarning(true, "MobiDeck"), vm.state.value.accessibilityWarning)
    }
}
