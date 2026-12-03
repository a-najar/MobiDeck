package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.youdroid.mobideck.desktop.server.camera.CameraRelease
import dev.youdroid.mobideck.desktop.server.camera.WebcamApi
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.skia.Image

/**
 * The phone's frames for the "MobiDeck Webcam" window, decoded off the UI thread ([decodeContext],
 * `Dispatchers.Default` in the app). Only the newest frame waits for the decoder: frames that arrive
 * while a decode runs replace each other (skipped, never queued), so a slow decode never builds up
 * latency. Active between [start] and [stop] (the window's lifetime); the frame source is
 * [WebcamApi.subscribeFrames] plus [WebcamApi.latestFrame] for a window opened mid-stream.
 */
class WebcamFrames<T : Any>(
    private val api: WebcamApi,
    private val scope: CoroutineScope,
    private val decode: (ByteArray) -> T?,
    private val decodeContext: CoroutineContext = Dispatchers.Default,
) {
    private val latest = MutableStateFlow<T?>(null)

    /** The newest decoded frame; null before the first one and after [stop] / [clear]. */
    val frame: StateFlow<T?> = latest.asStateFlow()

    private val lock = Any()
    private var generation = 0
    private var job: Job? = null
    private var subscription: CameraRelease? = null

    val active: Boolean get() = synchronized(lock) { job != null }

    /** Subscribes and starts decoding (idempotent). */
    fun start(): Unit = synchronized(lock) {
        if (job != null) return
        val run = ++generation
        val pending = AtomicReference<ByteArray?>(null)
        val wake = Channel<Unit>(Channel.CONFLATED)
        job = scope.launch(decodeContext) {
            for (signal in wake) {
                val jpeg = pending.getAndSet(null) ?: continue
                val image = runCatching { decode(jpeg) }.getOrNull() ?: continue // a corrupt JPEG is skipped
                synchronized(lock) { if (generation == run) latest.value = image }
            }
        }
        subscription = api.subscribeFrames { jpeg ->
            pending.set(jpeg)
            wake.trySend(Unit)
        }
        // Opened mid-stream: show the last frame now unless a newer one already arrived.
        api.latestFrame()?.let { frame -> if (pending.compareAndSet(null, frame.jpeg)) wake.trySend(Unit) }
    }

    /** Unsubscribes, stops decoding and forgets the frame (idempotent). */
    fun stop(): Unit = synchronized(lock) {
        generation++
        subscription?.release()
        subscription = null
        job?.cancel()
        job = null
        latest.value = null
    }

    /** The phone stopped: forget the last frame so a later stream never starts on a stale picture. */
    fun clear(): Unit = synchronized(lock) { latest.value = null }
}

/** Skia's JPEG decoder (no AWT, no ImageIO); null for bytes it can't decode. */
fun decodeJpeg(jpeg: ByteArray): ImageBitmap? = runCatching { Image.makeFromEncoded(jpeg).toComposeImageBitmap() }.getOrNull()
