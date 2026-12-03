package dev.youdroid.mobideck.desktop.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import dev.youdroid.mobideck.desktop.app.webcam.WebcamIntent
import dev.youdroid.mobideck.desktop.app.webcam.WebcamWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.awt.Dimension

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
        // Hoisted so "Show window" can also un-minimise it and bring it to the front.
        val windowState = rememberWindowState(size = DpSize(WINDOW_WIDTH.dp, WINDOW_HEIGHT.dp))
        var showRequests by remember { mutableIntStateOf(0) }
        val status by viewModels.status.state.collectAsState()
        DeckTray(
            state = status,
            onShowWindow = {
                windowVisible = true
                windowState.isMinimized = false
                showRequests++
            },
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
                state = windowState,
            ) {
                LaunchedEffect(Unit) { window.minimumSize = Dimension(MIN_WIDTH, MIN_HEIGHT) }
                // The reference's win.show() + focus(): an open window behind others comes forward.
                LaunchedEffect(showRequests) {
                    if (showRequests > 0) {
                        window.toFront()
                        window.requestFocus()
                    }
                }
                DeckTheme { AppShell(viewModels) }
            }
        }

        // -- WEBCAM-UI (phase 5): "MobiDeck Webcam" for OBS Window Capture; open = camera demand.
        val webcam by viewModels.webcam.state.collectAsState()
        if (webcam.windowShown) {
            val frame by viewModels.webcam.window.collectAsState()
            WebcamWindow(frame, webcam.windowFocusRequests, onClose = { viewModels.webcam.onIntent(WebcamIntent.WindowClosed) })
        }
    }
}

private const val WINDOW_WIDTH = 900
private const val WINDOW_HEIGHT = 680

/** Smallest window the deck editor stays usable in with a side panel open (rail + grid + panel). */
private const val MIN_WIDTH = 820
private const val MIN_HEIGHT = 600
