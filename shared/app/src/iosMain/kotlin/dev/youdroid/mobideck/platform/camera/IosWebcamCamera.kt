package dev.youdroid.mobideck.platform.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.UIKitView
import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.WebcamFrameGate
import dev.youdroid.mobideck.resources.Res
import dev.youdroid.mobideck.resources.webcam_preview
import org.jetbrains.compose.resources.stringResource

/**
 * [WebcamCamera] on AVFoundation ([WebcamCaptureSession]). The camera is open while this is
 * composed and released the moment it leaves the composition — leaving Webcam mode, pausing, the
 * Mac no longer wanting the camera, or a camera failure. A flip or a new demand reuses the session.
 * The screen stays on through the deck's own keep-screen-on (Webcam mode lives inside the deck).
 */
object IosWebcamCamera : WebcamCamera {
    @Composable
    override fun Preview(
        facing: CameraFacing,
        demand: CameraDemand,
        gate: WebcamFrameGate,
        onCameraFailed: () -> Unit,
        modifier: Modifier,
    ) {
        val currentOnCameraFailed by rememberUpdatedState(onCameraFailed)
        val camera = remember { WebcamCaptureSession(onFailed = { currentOnCameraFailed() }) }
        DisposableEffect(camera) { onDispose { camera.release() } }
        DisposableEffect(camera, facing, demand, gate) {
            camera.start(facing, demand, gate)
            onDispose { camera.stopFrames() }
        }
        val description = stringResource(Res.string.webcam_preview)
        UIKitView(factory = { camera.previewView }, modifier = modifier.semantics { contentDescription = description })
    }
}
