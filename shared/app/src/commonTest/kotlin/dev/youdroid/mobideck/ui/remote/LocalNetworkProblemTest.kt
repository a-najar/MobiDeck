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
}
