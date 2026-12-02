package dev.youdroid.mobideck.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.youdroid.mobideck.platform.camera.CameraAccess
import dev.youdroid.mobideck.platform.camera.IosCameraAuthorization
import dev.youdroid.mobideck.platform.camera.openIosAppSettings

/**
 * [PlatformPermissions] on iOS.
 *
 * - Local network: iOS has no API to ask or to read the answer; it prompts by itself on the first
 *   connection (text from `NSLocalNetworkUsageDescription`), so it reports granted. A refusal is
 *   detected by the Bonjour browse instead (`DiscoveryState.LocalNetworkDenied`).
 * - Camera: AVFoundation.
 * - Notifications: only Android's relay foreground-service notification needs them; iOS shows no
 *   transfer notification (a UIKit background task finishes an in-flight transfer instead), so it
 *   reports granted and never prompts.
 */
object IosPlatformPermissions : PlatformPermissions {
    override fun isGranted(permission: PlatformPermission): Boolean = when (permission) {
        PlatformPermission.Camera -> IosCameraAuthorization.access() == CameraAccess.Granted
        PlatformPermission.LocalNetwork, PlatformPermission.Notifications -> true
    }

    @Composable
    override fun rememberRequest(permission: PlatformPermission, onResult: (granted: Boolean) -> Unit): () -> Unit {
        val currentOnResult by rememberUpdatedState(onResult)
        return remember(permission) {
            when (permission) {
                PlatformPermission.Camera -> { { IosCameraAuthorization.request { currentOnResult(it) } } }
                PlatformPermission.LocalNetwork, PlatformPermission.Notifications -> { { currentOnResult(true) } }
            }
        }
    }

    override fun openAppSettings() = openIosAppSettings()
}
