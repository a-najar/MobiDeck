package dev.youdroid.mobideck.platform.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.FrameSize
import dev.youdroid.mobideck.domain.remote.WebcamRules
import dev.youdroid.mobideck.domain.remote.frameSize
import java.io.ByteArrayOutputStream

/**
 * Turns one RGBA camera image into the JPEG the Mac gets: rotated upright for how the phone is
 * held (the image's `rotationDegrees`), scaled to fit the demanded size, and NOT mirrored (analysis
 * images are never mirrored, even from the front camera, so the Mac shows what others see).
 * Runs on the analyzer thread; one instance per analyzer (it reuses its output buffer).
 */
internal class JpegFrameEncoder(private val quality: Int = WebcamRules.JPEG_QUALITY) {
    private val output = ByteArrayOutputStream(INITIAL_BUFFER_BYTES)

    fun encode(image: ImageProxy, demand: CameraDemand): ByteArray? {
        val rotation = image.imageInfo.rotationDegrees
        val size = frameSize(image.width, image.height, rotation, demand)
        val source = image.toBitmap()
        val upright = uprightScaled(source, rotation, size)
        output.reset()
        val encoded = upright.compress(Bitmap.CompressFormat.JPEG, quality, output)
        if (upright !== source) upright.recycle()
        source.recycle()
        return if (encoded) output.toByteArray() else null
    }

    private fun uprightScaled(source: Bitmap, rotationDegrees: Int, size: FrameSize): Bitmap {
        val quarterTurn = rotationDegrees % HALF_TURN != 0
        val rotatedWidth = if (quarterTurn) source.height else source.width
        if (rotationDegrees == 0 && size.width == source.width && size.height == source.height) return source
        val scale = size.width.toFloat() / rotatedWidth
        val matrix = Matrix().apply {
            postRotate(rotationDegrees.toFloat())
            postScale(scale, scale)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private companion object {
        const val INITIAL_BUFFER_BYTES = 256 * 1024
        const val HALF_TURN = 180
    }
}
