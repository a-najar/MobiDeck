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
import dev.youdroid.mobideck.desktop.server.CliCommand
import dev.youdroid.mobideck.desktop.server.printUsage
import dev.youdroid.mobideck.desktop.server.runHeadless
import dev.youdroid.mobideck.desktop.server.usage
import dev.youdroid.mobideck.desktop.app.shell.AppShell
import dev.youdroid.mobideck.desktop.app.shell.AppViewModels
import dev.youdroid.mobideck.desktop.app.tray.DeckTray
import dev.youdroid.mobideck.desktop.app.webcam.WebcamIntent
import dev.youdroid.mobideck.desktop.app.webcam.WebcamWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import dev.youdroid.mobideck.desktop.server.settings.FileInstanceLock
import java.awt.Dimension

/**
 * Tray app: the companion starts with the app; the window has a section rail (Status, Phones, Deck,
 * Settings). Closing the window keeps the companion running in the tray (like the Electron app).
 * Phase 6: `--headless start [--port N] [--dry-run]` runs only the companion ([AppLaunch]); the
 * login item's `--at-login` starts in the tray without the window.
 */
fun main(args: Array<String>) {
    val build = BuildInfo.load()
    when (val launch = AppLaunch.parse(args.toList(), build.channel)) {
        is AppLaunch.Headless -> runHeadlessApp(launch.command, build)
        is AppLaunch.Windowed -> runWindowed(launch, build)
    }
}

/** No window, tray or AWT: the bundle's companion alone, until SIGTERM / Ctrl-C. */
private fun runHeadlessApp(command: CliCommand, build: BuildInfo) {
    System.setProperty("java.awt.headless", "true") // before anything can touch AWT
    val program = "${build.channel.appName} ${AppLaunch.HEADLESS_FLAG}"
    when (command) {
        is CliCommand.Start -> {
            println("${build.channel.appName} ${build.version} (${build.channel.id}) headless")
            runHeadless(command, program)
        }
        is CliCommand.Usage -> printUsage(command, program, usage(program, build.channel.defaultPort))
    }
}

private fun runWindowed(launch: AppLaunch.Windowed, build: BuildInfo) {
    // LOGIN-SWITCH: a login launch meeting a running copy quits (the lock is held until exit).
    val platform = dev.youdroid.mobideck.desktop.server.actions.Platform.current()
    val lock = FileInstanceLock.forPlatform(build.channel.bundleId, platform).also { heldInstanceLock = it }
    // WIN-PACKAGING (phase 7): on Windows a second launch by the user shows the running copy's window.
    val handover = FileShowRequests.besideLock(lock.path)
    when (launch.decide(lock, platform)) {
        AppLaunch.LaunchDecision.Run -> Unit
        AppLaunch.LaunchDecision.QuitQuietly -> {
            println("${build.channel.appName} is already running; login launch skipped.")
            return
        }
        AppLaunch.LaunchDecision.HandOver -> {
            val sent = handover.send()
            println("${build.channel.appName} is already running; ${if (sent) "showing its window" else "could not reach it"}.")
            return
        }
    }
    WindowsAccessBridge.enable(platform) // before AWT: screen readers on Windows (phase 7 review)
    val externalShows = kotlinx.coroutines.flow.MutableStateFlow(0)
    if (platform == dev.youdroid.mobideck.desktop.server.actions.Platform.Windows) {
        handover.watch(CoroutineScope(SupervisorJob() + Dispatchers.Default)) { externalShows.value++ }
    }
    val services = createAppServices(launch.options, build)
    // LOGIN-SWITCH: before the companion's first start writes the data folder, so the first-run note
    // sees only what the Electron app left there. A few stat calls on the main thread, before any UI.
    runBlocking(Dispatchers.IO) { services.migration.recordFirstRun() }
    val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val viewModels = AppViewModels(services, uiScope)
    viewModels.start()

    application {
        // Launched at login: tray only (the reference's hidden start); "Show window" opens it.
        var windowVisible by remember { mutableStateOf(!launch.trayOnly) }
        // Hoisted so "Show window" can also un-minimise it and bring it to the front.
        val windowState = rememberWindowState(size = DpSize(WINDOW_WIDTH.dp, WINDOW_HEIGHT.dp))
        var showRequests by remember { mutableIntStateOf(0) }
        val status by viewModels.status.state.collectAsState()
        // WIN-PACKAGING: a second launch on Windows asked for the window (as the tray's "Show window").
        val handedOver by externalShows.collectAsState()
        LaunchedEffect(handedOver) {
            if (handedOver > 0) {
                windowVisible = true
                windowState.isMinimized = false
                showRequests++
            }
        }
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

/** Keeps the instance lock's channel reachable for the whole run (the OS frees it at exit). */
@Volatile
private var heldInstanceLock: FileInstanceLock? = null

private const val WINDOW_WIDTH = 900
private const val WINDOW_HEIGHT = 680

/** Smallest window the deck editor stays usable in with a side panel open (rail + grid + panel). */
private const val MIN_WIDTH = 820
private const val MIN_HEIGHT = 600
