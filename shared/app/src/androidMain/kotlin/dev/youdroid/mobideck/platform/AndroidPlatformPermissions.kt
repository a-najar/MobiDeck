package dev.youdroid.mobideck.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat

/** [PlatformPermissions] on Android runtime permissions. One the OS version doesn't have counts as granted. */
class AndroidPlatformPermissions(context: Context) : PlatformPermissions {
    private val appContext = context.applicationContext

    override fun isGranted(permission: PlatformPermission): Boolean {
        val name = permission.manifestName() ?: return true
        return ContextCompat.checkSelfPermission(appContext, name) == PackageManager.PERMISSION_GRANTED
    }

    @Composable
    override fun rememberRequest(permission: PlatformPermission, onResult: (granted: Boolean) -> Unit): () -> Unit {
        val currentOnResult by rememberUpdatedState(onResult)
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { currentOnResult(it) }
        val name = permission.manifestName()
        return remember(launcher, name) {
            { if (name == null) currentOnResult(true) else launcher.launch(name) }
        }
    }

    override fun openAppSettings() {
        appContext.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", appContext.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private companion object {
        /** Android 17 (API 37): first release that enforces local-network protection for target-37 apps. */
        const val LOCAL_NETWORK_ENFORCED_SDK = 37

        /** The manifest permission, or null when this Android version doesn't gate the feature. */
        fun PlatformPermission.manifestName(): String? = when (this) {
            PlatformPermission.LocalNetwork ->
                Manifest.permission.ACCESS_LOCAL_NETWORK.takeIf { Build.VERSION.SDK_INT >= LOCAL_NETWORK_ENFORCED_SDK }
            PlatformPermission.Camera -> Manifest.permission.CAMERA
            PlatformPermission.Notifications ->
                Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU }
        }
    }
}
