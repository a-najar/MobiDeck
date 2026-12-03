package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The extension's format when it asks; otherwise [CameraDemand.LOCAL] while anything local watches;
 * otherwise the extension's demand unchanged (service.ts `unionDemand`).
 */
fun unionDemand(extension: CameraDemand, localConsumers: Int): CameraDemand =
    if (extension.want || localConsumers <= 0) extension else CameraDemand.LOCAL

/**
 * The v1.5 camera service (port of desktop-companion/src/camera/service.ts `createCameraService`):
 * which phone streams, the demand as the union of the extension and the local consumers (Webcam
 * window, MJPEG viewers), frames fanned out to them, and the status the window's Webcam card shows.
 *
 * Thread-safe and non-blocking: all state sits behind one lock that is never held while calling out
 * (frame listeners, the link). [demand] changes only when the union really changes; [status] carries
 * the frame rate as of its last refresh (about once a second while frames flow).
 *
 * The link's state is followed on [Dispatchers.Unconfined], so a change is reflected before the
 * link's own setter returns (the link's I/O thread does the cheap re-derivation).
 */
class DefaultCameraService(
    private val link: CameraExtensionLink,
    private val clock: Clock = SystemClock,
) : CameraService {
    private val lock = Any()
    private val frameListeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()
    private val local = LocalCameraConsumer.entries.associateWith { 0 }.toMutableMap()
    private var streaming: CameraSource? = null
    private var latest: LatestFrame? = null
    private var streamUrl: String? = null
    private val forwardedAt = ArrayDeque<Long>()
    private var lastReportedFps = 0
    private var lastFpsReportAt: Long? = null
    private var closed = false

    private val mutableDemand = MutableStateFlow(unionDemand(link.state.value.demand, 0))
    override val demand: StateFlow<CameraDemand> = mutableDemand.asStateFlow()

    private val mutableStatus = MutableStateFlow(snapshot(link.state.value, fps = 0))
    override val status: StateFlow<CameraStatus> = mutableStatus.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val linkWatcher: Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        link.state.collect { synchronized(lock) { if (!closed) refresh(it) } }
    }

    override fun subscribeFrames(listener: (ByteArray) -> Unit): CameraRelease {
        frameListeners += listener
        return CameraRelease { frameListeners -= listener }
    }

    override fun latestFrame(): LatestFrame? = synchronized(lock) { if (streaming != null) latest else null }

    override fun addLocalConsumer(kind: LocalCameraConsumer): CameraRelease {
        changeConsumers(kind, +1)
        var released = false
        return CameraRelease {
            val first = synchronized(lock) { !released.also { released = true } }
            if (first) changeConsumers(kind, -1)
        }
    }

    private fun changeConsumers(kind: LocalCameraConsumer, delta: Int) = synchronized(lock) {
        local[kind] = local.getValue(kind) + delta
        refresh(link.state.value)
    }

    override fun streamStarted(source: CameraSource) {
        synchronized(lock) {
            if (streaming == source) return
            streaming = source
            emitStatus(link.state.value)
        }
        link.setSource(source.deviceName)
    }

    override fun streamStopped() {
        synchronized(lock) {
            if (streaming == null) return
            streaming = null
            latest = null
            forwardedAt.clear()
            emitStatus(link.state.value)
        }
        link.setSource(null)
    }

    override fun frame(jpeg: ByteArray): Boolean {
        // The extension only gets frames while it asks for them, exactly as before local consumers.
        val sentToExtension = link.state.value.demand.want && link.sendFrame(jpeg)
        val locals = synchronized(lock) {
            latest = LatestFrame(jpeg, clock.nowMillis())
            localCount() > 0
        }
        frameListeners.forEach { it(jpeg) }
        val delivered = sentToExtension || locals
        synchronized(lock) {
            val now = clock.nowMillis()
            if (delivered) forwardedAt.addLast(now)
            // The window's frame rate: refreshed about once a second, and only when it changed.
            val dueAt = lastFpsReportAt?.plus(FPS_WINDOW_MS)
            if ((dueAt == null || now >= dueAt) && fps(now) != lastReportedFps) emitStatus(link.state.value)
        }
        return delivered
    }

    override fun setStreamUrl(url: String?) = synchronized(lock) {
        if (url == streamUrl) return
        streamUrl = url
        emitStatus(link.state.value)
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        linkWatcher.cancel()
        scope.cancel()
        frameListeners.clear()
        link.close()
    }

    // ---- under the lock ----

    private fun localCount(): Int = local.values.sum()

    /** Re-derives the union; [demand] changes only on a real change (StateFlow equality), the status always. */
    private fun refresh(linkState: ExtensionLinkState) {
        mutableDemand.value = unionDemand(linkState.demand, localCount())
        emitStatus(linkState)
    }

    private fun emitStatus(linkState: ExtensionLinkState) {
        val now = clock.nowMillis()
        lastReportedFps = fps(now)
        lastFpsReportAt = now
        mutableStatus.value = snapshot(linkState, if (streaming != null) lastReportedFps else 0)
    }

    private fun fps(now: Long): Int {
        while (forwardedAt.isNotEmpty() && forwardedAt.first() <= now - FPS_WINDOW_MS) forwardedAt.removeFirst()
        return forwardedAt.size
    }

    private fun snapshot(linkState: ExtensionLinkState, fps: Int) = CameraStatus(
        extensionConnected = linkState.connected,
        demand = unionDemand(linkState.demand, localCount()),
        extensionWants = linkState.demand.want,
        windowOpen = local.getValue(LocalCameraConsumer.Window) > 0,
        streamViewers = local.getValue(LocalCameraConsumer.Viewer),
        streamUrl = streamUrl,
        streaming = streaming,
        fps = fps,
    )

    private companion object {
        const val FPS_WINDOW_MS = 1_000L
    }
}
