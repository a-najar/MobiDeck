package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import java.awt.Dimension
import kotlin.math.roundToInt

/** OBS Window Capture finds the window by this title. */
const val WEBCAM_WINDOW_TITLE = "MobiDeck Webcam"

/** Where a [source]-sized frame goes in a [target]-sized area: as large as fits, centred, aspect kept (black bars). */
internal data class Letterbox(val offset: IntOffset, val size: IntSize)

/** Pure: "contain" fit of [source] into [target], whole pixels, centred. */
internal fun letterbox(source: IntSize, target: IntSize): Letterbox {
    if (source.width <= 0 || source.height <= 0 || target.width <= 0 || target.height <= 0) {
        return Letterbox(IntOffset.Zero, IntSize.Zero)
    }
    val scale = minOf(target.width.toDouble() / source.width, target.height.toDouble() / source.height)
    val width = (source.width * scale).roundToInt().coerceIn(1, target.width)
    val height = (source.height * scale).roundToInt().coerceIn(1, target.height)
    return Letterbox(IntOffset((target.width - width) / 2, (target.height - height) / 2), IntSize(width, height))
}

/**
 * The "MobiDeck Webcam" window's content, for OBS Window Capture: the newest phone frame letterboxed
 * on black, or a calm line while there is none. Stateless; frames are decoded by [WebcamFrames].
 */
@Composable
fun WebcamWindowContent(state: WebcamWindowState, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(DeckTheme.colors.video), contentAlignment = Alignment.Center) {
        val frame = state.frame
        if (frame != null) {
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Phone camera" }) {
                val box = letterbox(IntSize(frame.width, frame.height), IntSize(size.width.toInt(), size.height.toInt()))
                drawImage(
                    frame,
                    srcSize = IntSize(frame.width, frame.height),
                    dstOffset = box.offset,
                    dstSize = box.size,
                    filterQuality = FilterQuality.Medium,
                )
            }
        } else {
            Column(
                Modifier.padding(DeckTheme.spacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
            ) {
                DeckText(state.waiting.orEmpty(), style = DeckTheme.typography.heading, color = DeckTheme.colors.textSecondary, textAlign = TextAlign.Center)
                if (state.waiting == WAITING_FOR_PHONE) {
                    DeckText(
                        "On the phone, open Webcam mode from the deck rail.",
                        style = DeckTheme.typography.caption,
                        color = DeckTheme.colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * The "MobiDeck Webcam" window (main.ts `openWebcamWindow`: 1280×720 content, at least 320×180, black).
 * Hosted by Main while [WebcamUiState.windowShown]; closing it tells the view model, which ends the
 * window's camera demand. [focusRequests] bumps bring it to the front. Never opened in tests.
 */
@Composable
fun WebcamWindow(state: WebcamWindowState, focusRequests: Int, onClose: () -> Unit) {
    val windowState = rememberWindowState(size = DpSize(WINDOW_WIDTH.dp, WINDOW_HEIGHT.dp))
    Window(onCloseRequest = onClose, title = WEBCAM_WINDOW_TITLE, state = windowState) {
        LaunchedEffect(Unit) { window.minimumSize = Dimension(MIN_WIDTH, MIN_HEIGHT) }
        LaunchedEffect(focusRequests) {
            if (focusRequests > 0) {
                windowState.isMinimized = false
                window.toFront()
                window.requestFocus()
            }
        }
        DeckTheme { WebcamWindowContent(state) }
    }
}

private const val WINDOW_WIDTH = 1280
private const val WINDOW_HEIGHT = 720
private const val MIN_WIDTH = 320
private const val MIN_HEIGHT = 180
