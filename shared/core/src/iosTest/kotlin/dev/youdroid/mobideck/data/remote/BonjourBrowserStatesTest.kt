package dev.youdroid.mobideck.data.remote

import platform.Network.nw_browser_state_cancelled
import platform.Network.nw_browser_state_failed
import platform.Network.nw_browser_state_invalid
import platform.Network.nw_browser_state_ready
import platform.Network.nw_browser_state_waiting
import platform.Network.nw_error_domain_dns
import platform.Network.nw_error_domain_posix
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BonjourBrowserStatesTest {

    private val econnrefused = 61

    @Test
    fun `nw browser states map to phases`() {
        assertEquals(BrowserPhase.Ready, browserPhase(nw_browser_state_ready))
        assertEquals(BrowserPhase.Waiting, browserPhase(nw_browser_state_waiting))
        assertEquals(BrowserPhase.Failed, browserPhase(nw_browser_state_failed))
        assertEquals(BrowserPhase.Cancelled, browserPhase(nw_browser_state_cancelled))
        assertEquals(BrowserPhase.Other, browserPhase(nw_browser_state_invalid))
    }

    @Test
    fun `only dns domain errors carry a dns sd code`() {
        assertEquals(DNS_SERVICE_ERR_POLICY_DENIED, dnsErrorCode(nw_error_domain_dns, -65570))
        assertNull(dnsErrorCode(nw_error_domain_posix, -65570))
    }

    @Test
    fun `policy denied and no auth both mean local network refused`() {
        assertTrue(isLocalNetworkDenial(-65570))
        assertTrue(isLocalNetworkDenial(-65555))
        assertFalse(isLocalNetworkDenial(null))
        assertFalse(isLocalNetworkDenial(econnrefused))
    }

    @Test
    fun `ready publishes results`() {
        assertEquals(BrowserReaction.PublishResults, browserReaction(BrowserPhase.Ready, null))
    }

    @Test
    fun `waiting on a refused local network publishes the denial and keeps browsing`() {
        assertEquals(BrowserReaction.PublishDenied, browserReaction(BrowserPhase.Waiting, DNS_SERVICE_ERR_POLICY_DENIED))
        assertEquals(BrowserReaction.PublishDenied, browserReaction(BrowserPhase.Waiting, DNS_SERVICE_ERR_NO_AUTH))
    }

    @Test
    fun `waiting for another reason is not shown`() {
        assertEquals(BrowserReaction.Ignore, browserReaction(BrowserPhase.Waiting, null))
        assertEquals(BrowserReaction.Ignore, browserReaction(BrowserPhase.Waiting, -65563))
    }

    @Test
    fun `failing on a refused local network publishes the denial then stops`() {
        assertEquals(BrowserReaction.PublishDeniedThenStop, browserReaction(BrowserPhase.Failed, DNS_SERVICE_ERR_POLICY_DENIED))
        assertEquals(BrowserReaction.PublishDeniedThenStop, browserReaction(BrowserPhase.Failed, DNS_SERVICE_ERR_NO_AUTH))
    }

    @Test
    fun `failing for another reason just stops`() {
        assertEquals(BrowserReaction.Stop, browserReaction(BrowserPhase.Failed, null))
        assertEquals(BrowserReaction.Stop, browserReaction(BrowserPhase.Failed, -65537))
    }

    @Test
    fun `cancelled and unknown states are ignored even with a denial code`() {
        assertEquals(BrowserReaction.Ignore, browserReaction(BrowserPhase.Cancelled, DNS_SERVICE_ERR_POLICY_DENIED))
        assertEquals(BrowserReaction.Ignore, browserReaction(BrowserPhase.Other, null))
    }
}
