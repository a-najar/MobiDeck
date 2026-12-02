package dev.youdroid.mobideck.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.runtime.collectAsState
import dev.youdroid.mobideck.desktop.app.companion.CompanionActions
import dev.youdroid.mobideck.desktop.app.companion.CompanionScreen
import dev.youdroid.mobideck.desktop.app.companion.CompanionViewModel
import dev.youdroid.mobideck.designsystem.theme.DeckColors
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Tray app: the companion starts with the app, the window shows status, pairing code and paired
 * phones; closing the window keeps the companion running in the tray (like the Electron app).
 */
fun main() {
    val api = createCompanionApi()
    val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val viewModel = CompanionViewModel(api, uiScope)
    val actions = CompanionActions.of(viewModel)
    viewModel.start()

    application {
        var windowVisible by remember { mutableStateOf(true) }
        val state by viewModel.state.collectAsState()
        val trayIcon = remember { DeckTrayIcon(DeckColors.Dark.accent) }
        val quit: () -> Unit = {
            uiScope.launch {
                api.stop()
                exitApplication()
            }
        }

        Tray(
            icon = trayIcon,
            tooltip = "MobiDeck · ${state.tray.statusLine}",
            onAction = { windowVisible = true },
            menu = {
                Item(state.tray.statusLine, enabled = false, onClick = {})
                Separator()
                Item(state.tray.showWindowLabel, onClick = { windowVisible = true })
                Item(state.tray.serverToggleLabel, enabled = !state.busy, onClick = viewModel::toggleServer)
                Separator()
                Item("Quit MobiDeck", onClick = quit)
            },
        )

        if (windowVisible) {
            Window(
                onCloseRequest = { windowVisible = false },
                title = "MobiDeck",
                state = rememberWindowState(size = DpSize(WINDOW_WIDTH.dp, WINDOW_HEIGHT.dp)),
            ) {
                DeckTheme { CompanionScreen(state, actions) }
            }
        }
    }
}

private const val WINDOW_WIDTH = 520
private const val WINDOW_HEIGHT = 680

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
