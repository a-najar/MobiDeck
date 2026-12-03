package dev.youdroid.mobideck.desktop.app

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.shell.AppShell
import dev.youdroid.mobideck.desktop.app.shell.AppViewModels
import dev.youdroid.mobideck.desktop.app.tray.DeckTray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Tray app: the companion starts with the app; the window has a section rail (Status, Phones, Deck,
 * Settings). Closing the window keeps the companion running in the tray (like the Electron app).
 */
fun main() {
    val services = createAppServices()
    val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val viewModels = AppViewModels(services, uiScope)
    viewModels.start()

    application {
        var windowVisible by remember { mutableStateOf(true) }
        val status by viewModels.status.state.collectAsState()
        DeckTray(
            state = status,
            onShowWindow = { windowVisible = true },
            onToggleServer = viewModels.status::toggleServer,
            onQuit = {
                uiScope.launch {
                    services.companion.stop()
                    exitApplication()
                }
            },
        )

        if (windowVisible) {
            Window(
                onCloseRequest = { windowVisible = false },
                title = "MobiDeck",
                state = rememberWindowState(size = DpSize(WINDOW_WIDTH.dp, WINDOW_HEIGHT.dp)),
            ) {
                DeckTheme { AppShell(viewModels) }
            }
        }
    }
}

private const val WINDOW_WIDTH = 900
private const val WINDOW_HEIGHT = 680
