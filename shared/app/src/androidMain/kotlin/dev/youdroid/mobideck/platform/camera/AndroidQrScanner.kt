package dev.youdroid.mobideck.platform.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import kotlinx.coroutines.awaitCancellation

/** [QrScanner] on CameraX + ZXing ([QrDecoder]); no Google Play services. */
class AndroidQrScanner(context: Context) : QrScanner {
    private val appContext = context.applicationContext

    override fun cameraAccess(): CameraAccess =
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            CameraAccess.Granted
        } else {
            CameraAccess.NotDetermined // Android may ask again; a refusal is learnt from the request result
        }

    @Composable
    override fun rememberCameraAccessRequest(onResult: (granted: Boolean) -> Unit): () -> Unit {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), onResult)
        return remember(launcher) { { launcher.launch(Manifest.permission.CAMERA) } }
    }

    override fun openAppSettings() {
        appContext.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", appContext.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Back camera preview plus a decoder on a background thread; unbinds when it leaves composition. */
    @Composable
    override fun CameraPreview(onText: (String) -> Unit, modifier: Modifier) {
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
            val filter = DistinctCodeFilter() // used only on the analyzer thread
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { image ->
                val text = image.use { decoder.decodeLuminance(it) }
                if (text != null && filter.accept(text)) {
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
        AndroidView(factory = { previewView }, modifier = modifier)
    }
}

/** The Y plane of a YUV_420_888 frame is already the greyscale image the decoder wants. */
private fun QrDecoder.decodeLuminance(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    if (plane.pixelStride != 1) return null
    val buffer = plane.buffer.duplicate().apply { rewind() }
    val bytes = ByteArray(buffer.remaining()).also(buffer::get)
    return decode(bytes, image.width, image.height, plane.rowStride)
}
