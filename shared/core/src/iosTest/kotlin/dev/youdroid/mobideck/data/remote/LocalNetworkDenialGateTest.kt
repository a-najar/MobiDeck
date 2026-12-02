package dev.youdroid.mobideck.data.remote

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Review follow-up: the first-run Local Network alert must not be shown as "access is off". */
class LocalNetworkDenialGateTest {

    private val gate = LocalNetworkDenialGate()

    @Test
    fun `a refusal while the system alert is up is held and not shown`() {
        gate.waitingDenied()

        assertFalse(gate.settle(appActive = false))
        assertTrue(gate.refusing) // a delayed ready must not publish results over it
    }

    @Test
    fun `tapping Allow drops the held refusal before it is ever shown`() {
        gate.waitingDenied()
        assertFalse(gate.settle(appActive = false))

        assertFalse(gate.ready()) // nothing was shown: the normal grace applies
        assertFalse(gate.refusing)
        assertFalse(gate.settle(appActive = true)) // the app-active re-check finds nothing to show
    }

    @Test
    fun `tapping Do Not Allow shows the refusal once the app is active again`() {
        gate.waitingDenied()
        assertFalse(gate.settle(appActive = false))

        assertTrue(gate.settle(appActive = true))
        assertFalse(gate.settle(appActive = true)) // shown once
    }

    @Test
    fun `a refusal with no alert pending is shown after the settle delay`() {
        gate.waitingDenied()

        assertTrue(gate.settle(appActive = true))
    }

    @Test
    fun `allowing in Settings after a shown refusal publishes results at once`() {
        gate.waitingDenied()
        gate.settle(appActive = true)

        assertTrue(gate.ready())
        assertFalse(gate.refusing)
    }

    @Test
    fun `a failed browser shows the refusal at once`() {
        gate.failedDenied()

        assertTrue(gate.refusing)
        assertFalse(gate.settle(appActive = true)) // already shown, not published twice
        assertTrue(gate.ready())
    }
}
