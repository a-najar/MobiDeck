package dev.youdroid.mobideck.desktop.app.webcam

import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/** Real JPEGs made with Skia (no camera, no files): a test card with coloured bands, [width]×[height]. */
internal object TestJpegs {
    fun card(width: Int, height: Int): ByteArray {
        val surface = Surface.makeRasterN32Premul(width, height)
        val canvas = surface.canvas
        val bands = intArrayOf(
            Color.makeRGB(230, 230, 230), Color.makeRGB(230, 210, 40), Color.makeRGB(40, 200, 210),
            Color.makeRGB(40, 190, 60), Color.makeRGB(200, 50, 190), Color.makeRGB(210, 40, 40), Color.makeRGB(40, 60, 210),
        )
        val bandWidth = width.toFloat() / bands.size
        bands.forEachIndexed { index, color ->
            canvas.drawRect(Rect.makeXYWH(index * bandWidth, 0f, bandWidth + 1, height * 0.75f), Paint().apply { this.color = color })
        }
        canvas.drawRect(Rect.makeXYWH(0f, height * 0.75f, width.toFloat(), height * 0.25f), Paint().apply { color = Color.makeRGB(25, 25, 35) })
        val data = checkNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, 85))
        return data.bytes
    }
}
