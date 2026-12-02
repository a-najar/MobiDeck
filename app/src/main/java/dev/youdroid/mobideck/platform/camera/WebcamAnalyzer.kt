package dev.youdroid.mobideck.platform.camera

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.WebcamFrameGate

/**
 * CameraX analyzer for Webcam mode, on its own background thread: skips frames the [gate] doesn't
 * want right now (rate limit) before spending time on JPEG encoding, then hands the JPEG over. The
 * gate drops it if the socket is backed up; nothing is ever buffered here.
 */
internal class WebcamAnalyzer(
    private val gate: WebcamFrameGate,
    private val demand: CameraDemand,
    private val encoder: JpegFrameEncoder = JpegFrameEncoder(),
) : ImageAnalysis.Analyzer {

    override fun analyze(image: ImageProxy) {
        image.use {
            if (!gate.wantsFrame()) return
            val jpeg = try {
                encoder.encode(it, demand)
            } catch (_: IllegalStateException) {
                null // an image CameraX couldn't convert; the next one will do
            } catch (_: IllegalArgumentException) {
                null
            }
            jpeg?.let(gate::deliver)
        }
    }
}
