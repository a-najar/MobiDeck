package dev.youdroid.mobideck.platform.camera

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Camera permission as far as the scan screen needs to know it. */
enum class CameraAccess {
    Granted,

    /** Not asked yet, or (Android) asked before but the OS may ask again. */
    NotDetermined,

    /** Refused for good (iOS denied/restricted): only the system settings page can change it. */
    Denied,
}

/**
 * Port for scanning the desktop's pairing QR code with the back camera.
 *
 * Android implements it with CameraX + ZXing (`AndroidQrScanner`), iOS with AVFoundation's
 * `AVCaptureMetadataOutput` (`IosQrScanner`). The scan screen owns the explanation and the flow;
 * scanning never pairs by itself — the text goes to the same confirmation screen a tapped link reaches.
 */
interface QrScanner {
    /** Current camera permission. Cheap; re-read when the screen comes back to the foreground. */
    fun cameraAccess(): CameraAccess

    /**
     * Returns an action that asks the OS for camera access. [onResult] gets the answer on the
     * main thread. Call the action only after the screen has explained why the camera is needed.
     */
    @Composable
    fun rememberCameraAccessRequest(onResult: (granted: Boolean) -> Unit): () -> Unit

    /** Opens this app's page in the system settings, after the user refused the camera for good. */
    fun openAppSettings()

    /**
     * Live back-camera preview that reports each distinct decoded QR text once, on the main thread.
     * Stops the camera when it leaves the composition. Shows nothing if the device has no camera.
     */
    @Composable
    fun CameraPreview(onText: (String) -> Unit, modifier: Modifier)
}
