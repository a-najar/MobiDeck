package dev.youdroid.mobideck.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.platform.camera.CameraAccess
import dev.youdroid.mobideck.platform.camera.QrScanner
import dev.youdroid.mobideck.platform.camera.WebcamCamera

/**
 * Everything the common screens need from the platform, built once by each platform's DI
 * (`AppContainer`) and handed down through [LocalPlatformServices] by `RemoteDeckRoute`.
 */
@Immutable
class PlatformServices(
    val capabilities: PlatformCapabilities,
    val permissions: PlatformPermissions,
    val display: DisplayControl,
    val qrScanner: QrScanner,
    val webcamCamera: WebcamCamera,
) {
    companion object {
        /** Nothing platform-specific: previews, tests and the design-system catalog. */
        val None = PlatformServices(
            capabilities = PlatformCapabilities(webcam = false, relayFileTransfer = false),
            permissions = PlatformPermissions.AllGranted,
            display = DisplayControl.None,
            qrScanner = NoQrScanner,
            webcamCamera = WebcamCamera.Unsupported,
        )
    }
}

/** The platform's services for the screen being composed; [PlatformServices.None] outside the route. */
val LocalPlatformServices = staticCompositionLocalOf { PlatformServices.None }

/** No camera: the scan screen explains, and the user can still type the address. */
private object NoQrScanner : QrScanner {
    override fun cameraAccess(): CameraAccess = CameraAccess.Denied

    @Composable
    override fun rememberCameraAccessRequest(onResult: (granted: Boolean) -> Unit): () -> Unit = { onResult(false) }

    override fun openAppSettings() = Unit

    @Composable
    override fun CameraPreview(onText: (String) -> Unit, modifier: Modifier) = Unit
}
