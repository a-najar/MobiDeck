package dev.youdroid.mobideck.ui.remote

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.youdroid.mobideck.R
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.parsePairingLink
import dev.youdroid.mobideck.platform.camera.QrDecoder
import java.util.concurrent.Executors
import kotlinx.coroutines.awaitCancellation

/**
 * Scan the QR code the desktop shows. Phone camera apps and Lens don't open `mobideck://` links,
 * so the app reads the code itself and hands the link to the same confirmation screen a tapped
 * link would reach — scanning never pairs by itself.
 *
 * The camera permission is asked here, with an explanation, only when the user chose to scan.
 */
@Composable
internal fun QrScanPane(onLink: (String) -> Unit, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.cameraGranted()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var notMobiDeck by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        denied = !ok
    }
    // The permission may be granted in Settings while we're away.
    LifecycleResumeEffect(Unit) {
        granted = context.cameraGranted()
        onPauseOrDispose { }
    }
    val spacing = DeckTheme.spacing
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = DeckTheme.sizes.contentMaxWidth).fillMaxWidth().padding(spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            DeckText(stringResource(R.string.qr_scan_title), style = DeckTheme.typography.heading)
            if (granted) {
                QrCameraView(
                    onText = { text ->
                        if (parsePairingLink(text) != null) onLink(text) else notMobiDeck = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(DeckTheme.shapes.large)
                        .border(DeckTheme.sizes.focusRingWidth, DeckTheme.colors.accent, DeckTheme.shapes.large),
                )
                DeckText(
                    stringResource(if (notMobiDeck) R.string.qr_scan_not_mobideck else R.string.qr_scan_hint),
                    color = if (notMobiDeck) DeckTheme.colors.warning else DeckTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            } else {
                DeckText(
                    stringResource(if (denied) R.string.qr_scan_permission_denied else R.string.qr_scan_permission),
                    color = DeckTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                if (denied) {
                    DeckButton(stringResource(R.string.qr_scan_open_settings), onClick = { context.openAppSettings() })
                } else {
                    DeckButton(stringResource(R.string.qr_scan_allow), onClick = { launcher.launch(Manifest.permission.CAMERA) })
                }
            }
            DeckButton(stringResource(R.string.remote_cancel), onClick = onCancel, variant = DeckButtonVariant.Ghost)
        }
    }
}

/** Back camera preview plus a decoder on a background thread; unbinds when it leaves composition. */
@Composable
private fun QrCameraView(onText: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnText by rememberUpdatedState(onText)
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(executor) { onDispose { executor.shutdown() } }

    LaunchedEffect(Unit) {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val decoder = QrDecoder()
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        var lastText: String? = null
        analysis.setAnalyzer(executor) { image ->
            val text = image.use { decoder.decodeLuminance(it) }
            // Report each distinct code once; the camera sees the same code many times a second.
            if (text != null && text != lastText) {
                lastText = text
                ContextCompat.getMainExecutor(context).execute { currentOnText(text) }
            }
        }
        try {
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        } catch (_: IllegalArgumentException) {
            return@LaunchedEffect // no back camera: the user can still type the address
        } catch (_: IllegalStateException) {
            return@LaunchedEffect
        }
        try {
            awaitCancellation()
        } finally {
            analysis.clearAnalyzer()
            provider.unbindAll()
        }
    }
    val description = stringResource(R.string.qr_scan_preview)
    AndroidView(factory = { previewView }, modifier = modifier.semantics { contentDescription = description })
}

/** The Y plane of a YUV_420_888 frame is already the greyscale image the decoder wants. */
private fun QrDecoder.decodeLuminance(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    if (plane.pixelStride != 1) return null
    val buffer = plane.buffer.duplicate().apply { rewind() }
    val bytes = ByteArray(buffer.remaining()).also(buffer::get)
    return decode(bytes, image.width, image.height, plane.rowStride)
}

private fun Context.cameraGranted(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private fun Context.openAppSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}
