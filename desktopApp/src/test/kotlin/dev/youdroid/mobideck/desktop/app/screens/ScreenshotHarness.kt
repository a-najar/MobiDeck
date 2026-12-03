package dev.youdroid.mobideck.desktop.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import java.io.File
import org.jetbrains.skia.EncodedImageFormat

/**
 * Renders a composable headlessly (Skia, no window, no Screen Recording permission) to
 * `desktopApp/build/screens/<name>.png`. Any screen can be rendered with fake ports:
 *
 * ```
 * Screenshots.render("status") { AppFrame(AppDestination.Status, {}) { StatusScreen(state, actions) } }
 * ```
 *
 * Sizes are in dp; the PNG is [density]× that (2 = Retina). Animations are advanced by
 * [settleNanos] so enter/selection animations have finished.
 */
object Screenshots {
    val directory: File = File(System.getProperty("mobideck.screens") ?: "build/screens")

    fun render(
        name: String,
        widthDp: Int = WINDOW_WIDTH_DP,
        heightDp: Int = WINDOW_HEIGHT_DP,
        density: Float = 2f,
        settleNanos: Long = 1_000_000_000L,
        content: @Composable () -> Unit,
    ): File {
        val scene = ImageComposeScene(
            width = (widthDp * density).toInt(),
            height = (heightDp * density).toInt(),
            density = Density(density),
        ) { DeckTheme { content() } }
        try {
            scene.render(0)
            val image = scene.render(settleNanos)
            val png = checkNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "PNG encoding failed for $name" }
            directory.mkdirs()
            return File(directory, "$name.png").apply { writeBytes(png.bytes) }
        } finally {
            scene.close()
        }
    }

    /** The main window's default size (Main.kt). */
    const val WINDOW_WIDTH_DP = 900
    const val WINDOW_HEIGHT_DP = 680
}
