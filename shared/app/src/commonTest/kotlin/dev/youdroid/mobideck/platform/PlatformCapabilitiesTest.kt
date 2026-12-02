package dev.youdroid.mobideck.platform

import dev.youdroid.mobideck.domain.remote.ClientFeatures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformCapabilitiesTest {

    @Test
    fun `full capabilities announce every client feature`() {
        assertEquals(ClientFeatures.ALL, PlatformCapabilities.Full.clientFeatures())
    }

    @Test
    fun `a platform without webcam and relay does not announce camera or relay`() {
        val features = PlatformCapabilities(webcam = false, relayFileTransfer = false).clientFeatures()

        assertFalse(ClientFeatures.CAMERA in features)
        assertFalse(ClientFeatures.RELAY in features)
        assertEquals(ClientFeatures.ALL - ClientFeatures.CAMERA - ClientFeatures.RELAY, features)
    }

    @Test
    fun `each capability gates only its own feature`() {
        val webcamOnly = PlatformCapabilities(webcam = true, relayFileTransfer = false).clientFeatures()

        assertTrue(ClientFeatures.CAMERA in webcamOnly)
        assertFalse(ClientFeatures.RELAY in webcamOnly)
    }
}
