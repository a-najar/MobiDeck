package dev.youdroid.mobideck.platform

import dev.youdroid.mobideck.domain.remote.ClientFeatures
import dev.youdroid.mobideck.platform.camera.IosWebcamCamera
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class IosPlatformCapabilitiesTest {

    @Test
    fun announcesCameraAndRelayLikeAndroid() {
        assertEquals(PlatformCapabilities.Full.clientFeatures(), IosPlatformCapabilities.clientFeatures())
        assertEquals(ClientFeatures.ALL, IosPlatformCapabilities.clientFeatures())
    }

    @Test
    fun webcamIsServedByTheAvFoundationCamera() {
        assertSame(IosWebcamCamera, iosPlatformServices().webcamCamera)
    }
}
