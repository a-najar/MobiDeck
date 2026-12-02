package dev.youdroid.mobideck.ui.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.youdroid.mobideck.di.AppContainer
import dev.youdroid.mobideck.di.appContainer
import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.FrameRateMeter
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.domain.remote.WebcamFrameGate
import dev.youdroid.mobideck.domain.remote.WebcamPhase
import dev.youdroid.mobideck.domain.remote.webcamPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/** What Webcam mode shows. The camera is open only while [isStreaming]. */
data class WebcamUiState(
    val phase: WebcamPhase = WebcamPhase.Unavailable,
    val facing: CameraFacing = CameraFacing.Back,
    /** The Mac's name for the status line ("Streaming to Studio Mac"). */
    val serverName: String? = null,
    /** Frames actually sent in the last second. */
    val framesPerSecond: Int = 0,
    /** The camera couldn't be opened (in use by another app, no such lens…). */
    val cameraFailed: Boolean = false,
    /** v1.6: which computer the stream goes to (its address); a tab switch moves the stream. */
    val targetAddress: String? = null,
) {
    val isStreaming: Boolean get() = phase is WebcamPhase.Streaming && !cameraFailed
}

/**
 * Webcam mode (PROTOCOL.md v1.5): streams this phone's camera to the Mac only while the mode is
 * open, the camera permission is granted, the user hasn't paused, the desktop offers `camera`, and
 * a Mac app actually wants the camera. Tells the desktop when streaming starts and stops; the
 * frames themselves go from the camera's analyzer thread straight to [DeckRemote.sendCameraFrame]
 * through a [WebcamFrameGate] (see [frameGate]).
 */
class WebcamViewModel(
    private val remote: DeckRemote,
    private val nowMs: () -> Long = monotonicMillis(),
) : ViewModel() {

    private data class Local(
        val open: Boolean = false,
        val permissionGranted: Boolean = false,
        val paused: Boolean = false,
        val facing: CameraFacing = CameraFacing.Back,
        val cameraFailed: Boolean = false,
    )

    private val local = MutableStateFlow(Local())
    private val framesPerSecond = MutableStateFlow(0)
    private val meter = FrameRateMeter()
    @Volatile private var lastFpsRefreshMs = Long.MIN_VALUE

    val state: StateFlow<WebcamUiState> =
        combine(remote.state, remote.serverFeatures, remote.cameraDemand, local, framesPerSecond) { connection, features, demand, ui, fps ->
            val connected = connection as? ConnectionState.Connected
            WebcamUiState(
                phase = webcamPhase(
                    available = ui.open && connected != null && ServerFeatures.CAMERA in features,
                    permissionGranted = ui.permissionGranted,
                    paused = ui.paused,
                    demand = demand,
                ),
                facing = ui.facing,
                serverName = connected?.serverName,
                framesPerSecond = fps,
                cameraFailed = ui.cameraFailed,
                targetAddress = connected?.endpoint?.address,
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, WebcamUiState())

    init {
        viewModelScope.launch { announceStreaming() }
        viewModelScope.launch { resetFrameRateWhenStreamingChanges() }
    }

    /** Webcam mode became visible / went away. Leaving it always stops the stream and the camera. */
    fun onOpen() = local.update { it.copy(open = true, paused = false, cameraFailed = false) }

    fun onClose() = local.update { it.copy(open = false) }

    fun onPermissionChanged(granted: Boolean) = local.update { it.copy(permissionGranted = granted) }

    fun onFlipCamera() = local.update { it.copy(facing = it.facing.flipped(), cameraFailed = false) }

    /** Stop: release the camera and stop sending, but stay in Webcam mode. */
    fun onPause() = local.update { it.copy(paused = true) }

    fun onResume() = local.update { it.copy(paused = false, cameraFailed = false) }

    /** The camera could not be opened; shown to the user, retried on flip or resume. */
    fun onCameraFailed() = local.update { it.copy(cameraFailed = true) }

    /** A fresh gate for one streaming session at [demand]'s rate. Its methods run on the analyzer thread. */
    fun frameGate(demand: CameraDemand): WebcamFrameGate =
        WebcamFrameGate(remote::sendCameraFrame, demand.fps, meter, nowMs, onAttempt = ::refreshFrameRate)

    /**
     * `cameraStatus` on every change of (streaming, facing, target computer); nothing before the
     * first start. After a tab switch the new computer hears "streaming" (the old one was told to stop).
     */
    private suspend fun announceStreaming() {
        var announced = false
        state.map { Triple(it.isStreaming, it.facing, it.targetAddress) }.distinctUntilChanged().collect { (streaming, facing, _) ->
            if (streaming || announced) remote.setCameraStreaming(streaming, facing)
            announced = streaming
        }
    }

    /** Analyzer thread: the status line's frame rate, recomputed at most once per second. */
    private fun refreshFrameRate() {
        val now = nowMs()
        if (lastFpsRefreshMs != Long.MIN_VALUE && now - lastFpsRefreshMs < FPS_REFRESH_MS) return
        lastFpsRefreshMs = now
        framesPerSecond.value = meter.framesPerSecond(now)
    }

    private suspend fun resetFrameRateWhenStreamingChanges() {
        state.map { it.isStreaming }.distinctUntilChanged().collect {
            meter.reset()
            lastFpsRefreshMs = Long.MIN_VALUE
            framesPerSecond.value = 0
        }
    }

    override fun onCleared() {
        // The process-wide socket outlives this ViewModel: make sure the desktop isn't left waiting.
        if (state.value.isStreaming) remote.setCameraStreaming(false, state.value.facing)
    }

    companion object {
        private const val FPS_REFRESH_MS = 1_000L

        /** Uses the process-wide container (Android: the Application; iOS: `IosAppContainer`). */
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { create(appContainer()) }
        }

        /** For hosts that hold their [AppContainer] explicitly. */
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { create(container) }
        }

        private fun create(container: AppContainer) = WebcamViewModel(container.deckRemote) // the active computer's link
    }
}

/** Milliseconds on a monotonic clock that started when it was made (only differences matter). */
private fun monotonicMillis(): () -> Long {
    val start = TimeSource.Monotonic.markNow()
    return { start.elapsedNow().inWholeMilliseconds }
}
