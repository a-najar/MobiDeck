package dev.youdroid.mobideck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Moved from RemoteDeckViewModelProfilesTest: the intent filter lives in :androidApp. */
class PairingDeepLinkTest {
    private val serverId = "8f1c2d3e-1111-4222-8333-944455556666"
    private val uri = "mobideck://pair?v=1&host=192.168.1.20&port=7710&id=$serverId&name=Studio%20Mac&code=123456"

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
