package dev.youdroid.mobideck.desktop.server.camera

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The window's [WebcamApi] over the camera service of the running server (companion.ts
 * `cameraStatus` / `setWebcamWindowOpen`). Outlives server restarts: [attach] when a server with the
 * camera is up, [detach] when it stops.
 *
 * - [status] is null while detached (stopped, or no camera on this platform): no Webcam card.
 * - An open window holds exactly one [LocalCameraConsumer.Window] on the attached service; it is
 *   re-registered on the next service if the window stays open across a restart.
 * - Frame subscribers stay subscribed across restarts (they get the frames of whichever service is attached).
 */
class CompanionWebcam : WebcamApi {
    /** Serialises attach / detach / window changes (held while calling into the service). */
    private val ops = Any()

    /** Guards [service] and [mutableStatus] only; never held while calling out (the service's status collector takes it). */
    private val statusLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val listeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()
    private val mutableStatus = MutableStateFlow<CameraStatus?>(null)
    override val status: StateFlow<CameraStatus?> = mutableStatus.asStateFlow()

    @Volatile private var service: CameraService? = null
    private var statusWatcher: Job? = null
    private var frameForwarding: CameraRelease? = null
    private var windowOpen = false
    private var windowConsumer: CameraRelease? = null

    /** The server started with [camera]: the card appears and an open window becomes demand on it. */
    fun attach(camera: CameraService) = synchronized(ops) {
        detach()
        synchronized(statusLock) { service = camera }
        frameForwarding = camera.subscribeFrames { jpeg -> listeners.forEach { it(jpeg) } }
        if (windowOpen) windowConsumer = camera.addLocalConsumer(LocalCameraConsumer.Window)
        statusWatcher = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            camera.status.collect { next -> synchronized(statusLock) { if (service === camera) mutableStatus.value = next } }
        }
    }

    /** The server stopped: no card; the window's demand and the frame forwarding are released. */
    fun detach() = synchronized(ops) {
        synchronized(statusLock) {
            service ?: return
            service = null
            mutableStatus.value = null
        }
        statusWatcher?.cancel()
        statusWatcher = null
        frameForwarding?.release()
        frameForwarding = null
        windowConsumer?.release()
        windowConsumer = null
    }

    override fun setWindowOpen(open: Boolean) = synchronized(ops) {
        if (open == windowOpen) return
        windowOpen = open
        if (open) {
            windowConsumer = service?.addLocalConsumer(LocalCameraConsumer.Window)
        } else {
            windowConsumer?.release()
            windowConsumer = null
        }
    }

    override fun subscribeFrames(listener: (ByteArray) -> Unit): CameraRelease {
        listeners += listener
        return CameraRelease { listeners -= listener }
    }

    override fun latestFrame(): LatestFrame? = service?.latestFrame()
}
