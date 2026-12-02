package dev.youdroid.mobideck.desktop.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckColors
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * Phase-1 shell: a tray icon and one window themed with [DeckTheme]. The DESKTOP-UI agent adds the
 * pairing-code panel, paired phones and server status (view models over `CompanionApi`).
 */
fun main() = application {
    var windowVisible by remember { mutableStateOf(true) }
    val trayIcon = remember { DeckTrayIcon(DeckColors.Dark.accent) }

    Tray(
        icon = trayIcon,
        tooltip = "MobiDeck",
        onAction = { windowVisible = true },
        menu = {
            Item("Show MobiDeck…", onClick = { windowVisible = true })
            Separator()
            Item("Quit MobiDeck", onClick = ::exitApplication)
        },
    )

    if (windowVisible) {
        Window(
            onCloseRequest = { windowVisible = false }, // closing the window keeps the companion in the tray
            title = "MobiDeck",
            state = rememberWindowState(size = DpSize(480.dp, 640.dp)),
        ) {
            DeckTheme { CompanionShell() }
        }
    }
}

@Composable
private fun CompanionShell() {
    Box(Modifier.fillMaxSize().background(DeckTheme.colors.background).padding(DeckTheme.spacing.xl)) {
        Column {
            DeckText("MobiDeck", style = DeckTheme.typography.title)
            DeckText(
                "Desktop companion (Compose preview build).",
                style = DeckTheme.typography.body,
                color = DeckTheme.colors.textSecondary,
            )
        }
    }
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
