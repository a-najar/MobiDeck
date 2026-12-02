package dev.youdroid.mobideck.platform.camera

import dev.youdroid.mobideck.domain.remote.CameraDemand
import kotlin.math.abs
import platform.UIKit.UIInterfaceOrientation
import platform.UIKit.UIInterfaceOrientationLandscapeLeft
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationPortraitUpsideDown

/**
 * The capture size Webcam mode asks AVFoundation for: the smallest session preset that covers the
 * Mac's demand (the encoder then scales down to fit exactly, never up). The counterpart of
 * Android's `webcamResolutionSelector`, and like it the aspect ratio is chosen first: presets are
 * 16:9 except [Vga] (4:3), so only a demand closer to 4:3 than to 16:9 can get [Vga] — a small
 * 16:9 demand (640×360) gets [Hd720] and arrives at full width instead of cropped to 480×360.
 */
internal enum class WebcamCaptureTier { Vga, Hd720, Hd1080 }

internal fun webcamCaptureTier(demand: CameraDemand): WebcamCaptureTier {
    val long = maxOf(demand.width, demand.height)
    val short = minOf(demand.width, demand.height).coerceAtLeast(1)
    val ratio = long.toDouble() / short
    val fourByThree = abs(ratio - FOUR_BY_THREE) < abs(ratio - SIXTEEN_BY_NINE)
    return when {
        fourByThree && long <= VGA_LONG && short <= VGA_SHORT -> WebcamCaptureTier.Vga
        long <= HD720_LONG && short <= HD720_SHORT -> WebcamCaptureTier.Hd720
        else -> WebcamCaptureTier.Hd1080
    }
}

/**
 * `AVCaptureConnection.videoRotationAngle` that makes the camera upright for [orientation] (how the
 * interface is held, as Android uses the display rotation). Used for both the preview layer and the
 * frames sent to the Mac, so the Mac sees what the phone shows. Unknown counts as portrait.
 */
internal fun uprightRotationAngle(orientation: UIInterfaceOrientation): Double = when (orientation) {
    UIInterfaceOrientationLandscapeRight -> 0.0
    UIInterfaceOrientationLandscapeLeft -> 180.0
    UIInterfaceOrientationPortraitUpsideDown -> 270.0
    else -> 90.0
}

private const val FOUR_BY_THREE = 4.0 / 3.0
private const val SIXTEEN_BY_NINE = 16.0 / 9.0
private const val VGA_LONG = 640
private const val VGA_SHORT = 480
private const val HD720_LONG = 1280
private const val HD720_SHORT = 720
