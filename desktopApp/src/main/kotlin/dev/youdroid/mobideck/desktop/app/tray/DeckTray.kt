package dev.youdroid.mobideck.desktop.app.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import dev.youdroid.mobideck.desktop.app.status.StatusUiState
import dev.youdroid.mobideck.designsystem.theme.DeckColors

/**
 * The menu-bar / tray item: status line, show window, start/stop, quit (like the Electron app's
 * tray). Closing the window keeps the companion running here.
 */
@Composable
fun ApplicationScope.DeckTray(
    state: StatusUiState,
    onShowWindow: () -> Unit,
    onToggleServer: () -> Unit,
    onQuit: () -> Unit,
) {
    val icon = remember { DeckTrayIcon(DeckColors.Dark.accent) }
    Tray(
        icon = icon,
        tooltip = "MobiDeck · ${state.tray.statusLine}",
        onAction = onShowWindow,
        menu = {
            Item(state.tray.statusLine, enabled = false, onClick = {})
            Separator()
            Item(state.tray.showWindowLabel, onClick = onShowWindow)
            Item(state.tray.serverToggleLabel, enabled = !state.busy, onClick = onToggleServer)
            Separator()
            Item("Quit MobiDeck", onClick = onQuit)
        },
    )
}

/** A rounded key in the accent colour; template-image tray icons come with packaging (phase 6). */
private class DeckTrayIcon(private val color: Color) : Painter() {
    override val intrinsicSize: Size = Size(ICON_SIZE, ICON_SIZE)

    override fun DrawScope.onDraw() {
        val inset = size.minDimension * INSET_FRACTION
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(size.width - 2 * inset, size.height - 2 * inset),
            cornerRadius = CornerRadius(size.minDimension * RADIUS_FRACTION),
        )
    }

    private companion object {
        const val ICON_SIZE = 32f
        const val INSET_FRACTION = 0.12f
        const val RADIUS_FRACTION = 0.22f
    }
}
