package dev.youdroid.mobideck.platform

import androidx.compose.runtime.Composable

/** The runtime permissions the screens ask for, each only when the feature needing it is used. */
enum class PlatformPermission {
    /** Reaching computers on the Wi-Fi (Android 17+ `ACCESS_LOCAL_NETWORK`; iOS asks by itself). */
    LocalNetwork,

    /** Webcam mode (Android `CAMERA`, iOS `AVCaptureDevice`). The QR scan uses [dev.youdroid.mobideck.platform.camera.QrScanner]. */
    Camera,

    /** The relay transfer notification (Android 13+ `POST_NOTIFICATIONS`). */
    Notifications,
}

/**
 * Port for runtime permissions. Android: `AndroidPlatformPermissions` (ContextCompat + activity
 * result launcher); iOS: `IosPlatformPermissions` (AVFoundation for the camera). A permission the
 * platform doesn't have (old Android, local network on iOS) reports granted.
 */
interface PlatformPermissions {
    /** Cheap; re-read when the screen comes back to the foreground (the user may change it in Settings). */
    fun isGranted(permission: PlatformPermission): Boolean

    /**
     * Returns an action that asks the OS for [permission]. [onResult] gets the answer on the main
     * thread. Call the action only after the screen has explained why it is needed.
     */
    @Composable
    fun rememberRequest(permission: PlatformPermission, onResult: (granted: Boolean) -> Unit): () -> Unit

    /** Opens this app's page in the system settings, after the user refused a permission for good. */
    fun openAppSettings()

    /** Everything granted, nothing asked: previews, tests and the catalog. */
    object AllGranted : PlatformPermissions {
        override fun isGranted(permission: PlatformPermission) = true

        @Composable
        override fun rememberRequest(permission: PlatformPermission, onResult: (granted: Boolean) -> Unit): () -> Unit =
            { onResult(true) }

        override fun openAppSettings() = Unit
    }
}
