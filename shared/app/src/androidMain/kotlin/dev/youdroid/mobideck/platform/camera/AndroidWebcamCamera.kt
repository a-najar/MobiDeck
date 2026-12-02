package dev.youdroid.mobideck.platform.camera

import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import dev.youdroid.mobideck.resources.Res
import dev.youdroid.mobideck.resources.webcam_preview
import org.jetbrains.compose.resources.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.WebcamFrameGate
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlinx.coroutines.awaitCancellation

/** [WebcamCamera] on CameraX: [WebcamCameraView] plus [WebcamAnalyzer] → JPEG → the frame gate. */
object AndroidWebcamCamera : WebcamCamera {
    @Composable
    override fun Preview(
        facing: CameraFacing,
        demand: CameraDemand,
        gate: WebcamFrameGate,
        onCameraFailed: () -> Unit,
        modifier: Modifier,
    ) = WebcamCameraView(facing, demand, gate, onCameraFailed, modifier)
}

/**
 * The open camera while Webcam mode streams: a live preview plus the analyzer that feeds [gate].
 * The camera is bound while this is composed and released (unbindAll) the moment it leaves the
 * composition — leaving Webcam mode, pausing, or the Mac no longer wanting the camera.
 */
@Composable
private fun WebcamCameraView(
    facing: CameraFacing,
    demand: CameraDemand,
    gate: WebcamFrameGate,
    onCameraFailed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Frames go out upright for how the phone is held right now (an Activity recreation on rotation
    // re-runs the binding with the new rotation).
    val rotation = LocalView.current.display?.rotation ?: Surface.ROTATION_0
    val currentOnCameraFailed by rememberUpdatedState(onCameraFailed)
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            // The screen stays on while the camera is live (this view exists only then); a view's
            // own flag, so it never fights the deck's keep-screen-on.
            keepScreenOn = true
        }
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(analysisExecutor) { onDispose { analysisExecutor.shutdown() } }

    LaunchedEffect(facing, demand, gate, rotation) {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val resolution = webcamResolutionSelector(demand)
        val preview = Preview.Builder()
            .setResolutionSelector(resolution)
            .setTargetRotation(rotation)
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolution)
            .setTargetRotation(rotation)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST) // never queue camera frames
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
            .also { it.setAnalyzer(analysisExecutor, WebcamAnalyzer(gate, demand)) }
        try {
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, facing.selector(), preview, analysis)
        } catch (_: IllegalArgumentException) {
            currentOnCameraFailed() // no such lens on this phone
            return@LaunchedEffect
        } catch (_: IllegalStateException) {
            currentOnCameraFailed()
            return@LaunchedEffect
        }
        try {
            awaitCancellation()
        } finally {
            analysis.clearAnalyzer()
            provider.unbindAll()
        }
    }
    val description = stringResource(Res.string.webcam_preview)
    AndroidView(factory = { previewView }, modifier = modifier.semantics { contentDescription = description })
}

private fun CameraFacing.selector(): CameraSelector = when (this) {
    CameraFacing.Front -> CameraSelector.DEFAULT_FRONT_CAMERA
    CameraFacing.Back -> CameraSelector.DEFAULT_BACK_CAMERA
}

/** Closest camera size to the demand (sensor sizes are landscape), in the demand's aspect ratio. */
private fun webcamResolutionSelector(demand: CameraDemand): ResolutionSelector {
    val long = maxOf(demand.width, demand.height)
    val short = minOf(demand.width, demand.height)
    val ratio = long.toFloat() / short
    val aspect = if (abs(ratio - FOUR_BY_THREE) < abs(ratio - SIXTEEN_BY_NINE)) {
        AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
    } else {
        AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
    }
    return ResolutionSelector.Builder()
        .setAspectRatioStrategy(aspect)
        .setResolutionStrategy(ResolutionStrategy(Size(long, short), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
        .build()
}

private const val FOUR_BY_THREE = 4f / 3f
private const val SIXTEEN_BY_NINE = 16f / 9f
