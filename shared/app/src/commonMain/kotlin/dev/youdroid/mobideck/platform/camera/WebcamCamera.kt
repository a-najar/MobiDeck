package dev.youdroid.mobideck.platform.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.WebcamFrameGate

/**
 * Port for Webcam mode's live camera (PROTOCOL.md v1.5). Android: `AndroidWebcamCamera` (CameraX);
 * iOS: `IosWebcamCamera` (AVFoundation).
 * Only reached when `PlatformCapabilities.webcam` is on.
 */
interface WebcamCamera {
    /**
     * The open camera: a live preview plus the frame pipeline that feeds [gate] at [demand]'s size.
     * The camera is bound while this is composed and released the moment it leaves the composition.
     * [onCameraFailed] runs when the camera can't be opened (in use, no such lens).
     */
    @Composable
    fun Preview(
        facing: CameraFacing,
        demand: CameraDemand,
        gate: WebcamFrameGate,
        onCameraFailed: () -> Unit,
        modifier: Modifier,
    )

    /** No camera: reports a failure, so the screen says so instead of waiting forever. */
    object Unsupported : WebcamCamera {
        @Composable
        override fun Preview(
            facing: CameraFacing,
            demand: CameraDemand,
            gate: WebcamFrameGate,
            onCameraFailed: () -> Unit,
            modifier: Modifier,
        ) {
            LaunchedEffect(Unit) { onCameraFailed() }
        }
    }
}
