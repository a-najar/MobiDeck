package dev.youdroid.mobideck.platform.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView

/** [QrScanner] on AVFoundation: `AVCaptureMetadataOutput` detects QR codes natively, no decoder library. */
class IosQrScanner : QrScanner {
    override fun cameraAccess(): CameraAccess = IosCameraAuthorization.access()

    @Composable
    override fun rememberCameraAccessRequest(onResult: (granted: Boolean) -> Unit): () -> Unit {
        val currentOnResult by rememberUpdatedState(onResult)
        return remember { { IosCameraAuthorization.request { currentOnResult(it) } } }
    }

    override fun openAppSettings() = openIosAppSettings()

    @Composable
    override fun CameraPreview(onText: (String) -> Unit, modifier: Modifier) {
        val currentOnText by rememberUpdatedState(onText)
        val camera = remember { QrCaptureSession(onText = { currentOnText(it) }) }
        DisposableEffect(camera) {
            camera.start()
            onDispose { camera.stop() }
        }
        UIKitView(factory = { camera.previewView }, modifier = modifier)
    }
}
