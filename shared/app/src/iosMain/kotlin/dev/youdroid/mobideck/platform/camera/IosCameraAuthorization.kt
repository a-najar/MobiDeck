package dev.youdroid.mobideck.platform.camera

import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** Camera permission on AVFoundation, shared by the QR scan and the permissions port. */
internal object IosCameraAuthorization {
    fun access(): CameraAccess =
        when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> CameraAccess.Granted
            AVAuthorizationStatusNotDetermined -> CameraAccess.NotDetermined
            else -> CameraAccess.Denied // denied by the user, or restricted (parental controls / MDM)
        }

    /** Shows the system prompt (only the first time); [onResult] runs on the main thread. */
    fun request(onResult: (granted: Boolean) -> Unit) {
        AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
            // The completion handler runs on an arbitrary queue.
            dispatch_async(dispatch_get_main_queue()) { onResult(granted) }
        }
    }
}

/** Opens this app's page in the Settings app. */
internal fun openIosAppSettings() {
    val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
    UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any>(), completionHandler = null)
}
