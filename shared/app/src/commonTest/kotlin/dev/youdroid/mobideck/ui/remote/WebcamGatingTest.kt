package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.platform.PlatformServices
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebcamGatingTest {
    private val connected = ConnectionState.Connected(DesktopEndpoint("10.0.0.2", 7710, "Mac"), "Mac", RemoteProfile("P", 1, 1, emptyList()))
    private val offersCamera = RemoteDeckUiState(connection = connected, serverFeatures = setOf(ServerFeatures.CAMERA))

    @Test
    fun `webcam mode needs the desktop's camera relay and a connection`() {
        assertTrue(offersCamera.canUseWebcam(platformSupportsWebcam = true))
        assertFalse(RemoteDeckUiState(connection = connected).canUseWebcam(platformSupportsWebcam = true))
        assertFalse(RemoteDeckUiState(serverFeatures = setOf(ServerFeatures.CAMERA)).canUseWebcam(platformSupportsWebcam = true))
    }

    @Test
    fun `webcam mode stays hidden on a platform without the camera pipeline`() {
        assertFalse(offersCamera.canUseWebcam(platformSupportsWebcam = false))
    }

    @Test
    fun `the default platform services turn every optional feature off`() {
        val capabilities = PlatformServices.None.capabilities
        assertFalse(capabilities.webcam)
        assertFalse(capabilities.relayFileTransfer)
    }
}
