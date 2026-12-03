package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.ui.graphics.ImageBitmap
import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.camera.NoSystemExtensionActivator
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionActivator
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionStatus
import dev.youdroid.mobideck.desktop.server.camera.WebcamApi
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the Status screen's Webcam card and the window host need. */
data class WebcamUiState(
    /** The card; null = no card (no camera: not macOS, or the server isn't running). */
    val view: WebcamView? = null,
    /** A short line under the card ("Copied the stream URL."); it hides after a few seconds. */
    val message: String? = null,
    /** "Use in Zoom/Meet with OBS" is expanded. */
    val howToOpen: Boolean = false,
    /** The "MobiDeck Webcam" window is up (Main hosts it while true). */
    val windowShown: Boolean = false,
    /** Bumped by "Open webcam window" while the window is already up: bring it to the front. */
    val windowFocusRequests: Int = 0,
    /** Phase 6: the embedded Camera Extension's install row (always present while the card is). */
    val extension: ExtensionRowView = extensionRow(SystemExtensionStatus.Unknown),
)

/** The "MobiDeck Webcam" window's content: the newest frame, or why there is none. */
data class WebcamWindowState(
    val frame: ImageBitmap? = null,
    /** Shown instead of a frame (null while a frame shows). */
    val waiting: String? = WAITING_FOR_PHONE,
)

sealed interface WebcamIntent {
    /** "Open webcam window": opens it, or brings it forward when it is already open. */
    data object OpenWindow : WebcamIntent

    /** The window was closed (its close button, or the app quitting). */
    data object WindowClosed : WebcamIntent

    /** "Copy": the stream page URL to the clipboard. */
    data object CopyUrl : WebcamIntent

    data object ToggleHowTo : WebcamIntent

    /** Phase 6: "Install camera" / "Try again": the activation request for the embedded extension. */
    data object InstallExtension : WebcamIntent

    /** Phase 6: "Open System Settings" while macOS waits for the user's approval. */
    data object OpenExtensionSettings : WebcamIntent
}

/**
 * The Webcam card and the "MobiDeck Webcam" window (app/renderer/webcam.ts + the window parts of
 * app/main.ts) over [WebcamApi]. An open window is camera demand ([WebcamApi.setWindowOpen]), re-sent
 * when the camera comes back (the server restarted) while the window stays open, as main.ts does on
 * a new companion. Frames are decoded by [WebcamFrames] off the UI thread, only while the window is up;
 * a phone that stops sending without saying so (over 1.5 s without a frame) shows the waiting state
 * again rather than a frozen picture.
 *
 * Phase 6: the install row of the embedded Camera Extension over [systemExtension] (checked once at
 * start, then every [approvalPollMs] while macOS waits for the user's approval in System Settings,
 * which happens outside the app). The activator runs its helper off the UI thread.
 */
class WebcamViewModel(
    private val api: WebcamApi,
    private val copyText: suspend (String) -> Boolean,
    private val scope: CoroutineScope,
    decode: (ByteArray) -> ImageBitmap? = ReusingJpegDecoder()::decode,
    decodeContext: CoroutineContext = Dispatchers.Default,
    private val messageMs: Long = MESSAGE_MS,
    clock: Clock = SystemClock,
    private val systemExtension: SystemExtensionActivator = NoSystemExtensionActivator(),
    private val approvalPollMs: Long = APPROVAL_POLL_MS,
) {
    private data class Local(
        val message: String? = null,
        val howToOpen: Boolean = false,
        val windowShown: Boolean = false,
        val focusRequests: Int = 0,
    )

    private val local = MutableStateFlow(Local())
    private var messageJob: Job? = null
    private var approvalPoll: Job? = null
    private val frames = WebcamFrames(api, scope, decode, decodeContext, clock)

    val state: StateFlow<WebcamUiState> = combine(api.status, local, systemExtension.status) { status, local, ext ->
        WebcamUiState(webcamView(status), local.message, local.howToOpen, local.windowShown, local.focusRequests, extensionRow(ext))
    }.stateIn(scope, SharingStarted.Eagerly, WebcamUiState(webcamView(api.status.value), extension = extensionRow(systemExtension.status.value)))

    val window: StateFlow<WebcamWindowState> = combine(api.status, frames.frame) { status, frame ->
        when {
            status == null -> WebcamWindowState(waiting = CAMERA_OFF)
            status.streaming == null || frame == null -> WebcamWindowState(waiting = WAITING_FOR_PHONE)
            else -> WebcamWindowState(frame, waiting = null)
        }
    }.stateIn(scope, SharingStarted.Eagerly, WebcamWindowState())

    init {
        // A restarted server forgot the open window: tell it again (main.ts `setWebcamWindowOpen(true)` on a new companion).
        api.status.map { it != null }.distinctUntilChanged()
            .onEach { available -> if (available && local.value.windowShown) api.setWindowOpen(true) }
            .launchIn(scope)
        // The phone stopped: the next stream must not start on its last picture.
        api.status.map { it?.streaming != null }.distinctUntilChanged()
            .onEach { streaming -> if (!streaming) frames.clear() }
            .launchIn(scope)
        // Phase 6: where the Camera Extension is; re-checked while the user is asked to approve it.
        scope.launch { systemExtension.refresh() }
        systemExtension.status.map { it == SystemExtensionStatus.NeedsApproval }.distinctUntilChanged()
            .onEach { waiting -> approvalPoll?.cancel(); approvalPoll = if (waiting) pollApproval() else null }
            .launchIn(scope)
    }

    private fun pollApproval(): Job = scope.launch {
        while (true) {
            delay(approvalPollMs)
            systemExtension.refresh()
        }
    }

    fun onIntent(intent: WebcamIntent) {
        when (intent) {
            WebcamIntent.OpenWindow -> openWindow()
            WebcamIntent.WindowClosed -> closeWindow()
            WebcamIntent.CopyUrl -> copyUrl()
            WebcamIntent.ToggleHowTo -> local.update { it.copy(howToOpen = !it.howToOpen) }
            WebcamIntent.InstallExtension -> scope.launch { systemExtension.activate() }
            WebcamIntent.OpenExtensionSettings -> scope.launch { systemExtension.openApprovalSettings() }
        }
    }

    private fun openWindow() {
        if (local.value.windowShown) {
            local.update { it.copy(focusRequests = it.focusRequests + 1) }
            return
        }
        if (api.status.value == null) return show(CAMERA_OFF)
        local.update { it.copy(windowShown = true) }
        api.setWindowOpen(true)
        frames.start()
    }

    private fun closeWindow() {
        if (!local.value.windowShown) return
        local.update { it.copy(windowShown = false) }
        frames.stop()
        api.setWindowOpen(false)
    }

    private fun copyUrl() {
        val url = state.value.view?.streamUrl ?: return show(STREAM_OFF)
        scope.launch { show(if (copyText(url)) "Copied the stream URL." else "Couldn't copy the stream URL.") }
    }

    private fun show(text: String) {
        local.update { it.copy(message = text) }
        messageJob?.cancel()
        messageJob = scope.launch {
            delay(messageMs)
            local.update { it.copy(message = null) }
        }
    }

    companion object {
        /** webcam.ts hides its message line after 4 s. */
        const val MESSAGE_MS = 4_000L

        /** How often "Needs approval" re-checks (one short helper run each). */
        const val APPROVAL_POLL_MS = 5_000L
    }
}

internal const val WAITING_FOR_PHONE = "Waiting for the phone…"
internal const val CAMERA_OFF = "The webcam is available while MobiDeck is running."
internal const val STREAM_OFF = "The local stream is not running."
