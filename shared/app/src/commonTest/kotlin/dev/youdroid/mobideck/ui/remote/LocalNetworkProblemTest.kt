package dev.youdroid.mobideck.ui.remote

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalNetworkProblemTest {

    @Test
    fun `granted and not blocked shows the deck`() {
        assertNull(localNetworkProblem(granted = true, denied = false, blockedBySystem = false))
    }

    @Test
    fun `android permission not asked yet explains then asks`() {
        assertEquals(LocalNetworkProblem.NotAsked, localNetworkProblem(granted = false, denied = false, blockedBySystem = false))
    }

    @Test
    fun `android permission refused offers settings`() {
        assertEquals(LocalNetworkProblem.Denied, localNetworkProblem(granted = false, denied = true, blockedBySystem = false))
    }

    @Test
    fun `ios refusal reported by discovery shows the same explainer although the permission reads granted`() {
        assertEquals(LocalNetworkProblem.BlockedBySystem, localNetworkProblem(granted = true, denied = false, blockedBySystem = true))
    }

    // ---- Android deep link: mobideck://pair cold-starting the app on Android 17 ----

    @Test
    fun `a pending pairing link is shown before the not-asked explainer`() {
        // Before the fix this answered NotAsked: the explainer replaced the "Pair with this computer?" prompt.
        assertNull(localNetworkProblem(granted = false, denied = false, blockedBySystem = false, pairingLinkPending = true))
    }

    @Test
    fun `a pending pairing link does not hide a refusal or a system block`() {
        assertEquals(LocalNetworkProblem.Denied, localNetworkProblem(granted = false, denied = true, blockedBySystem = false, pairingLinkPending = true))
        assertEquals(LocalNetworkProblem.BlockedBySystem, localNetworkProblem(granted = true, denied = false, blockedBySystem = true, pairingLinkPending = true))
    }

    @Test
    fun `pair with the permission granted pairs at once and asks nothing`() {
        val calls = mutableListOf<String>()
        PairAfterPermission().onConfirm(granted = true, request = { calls += "request" }, confirm = { calls += "confirm" })
        assertEquals(listOf("confirm"), calls)
    }

    @Test
    fun `pair without the permission asks first and pairs once granted, after networking starts`() {
        val calls = mutableListOf<String>()
        val gate = PairAfterPermission()
        gate.onConfirm(granted = false, request = { calls += "request" }, confirm = { calls += "confirm" })
        assertEquals(listOf("request"), calls)
        gate.onPermissionResult(granted = true, ready = { calls += "ready" }, confirm = { calls += "confirm" })
        assertEquals(listOf("request", "ready", "confirm"), calls)
        gate.onPermissionResult(granted = true, ready = { calls += "ready" }, confirm = { calls += "confirm" })
        assertEquals(3, calls.size, "one confirmation per tap")
    }

    @Test
    fun `a refused permission does not pair, and an unrelated grant never pairs`() {
        val calls = mutableListOf<String>()
        val gate = PairAfterPermission()
        gate.onPermissionResult(granted = true, ready = { calls += "ready" }, confirm = { calls += "confirm" })
        gate.onConfirm(granted = false, request = { calls += "request" }, confirm = { calls += "confirm" })
        gate.onPermissionResult(granted = false, ready = { calls += "ready" }, confirm = { calls += "confirm" })
        gate.onPermissionResult(granted = true, ready = { calls += "ready" }, confirm = { calls += "confirm" })
        assertEquals(listOf("request"), calls)
    }
}
