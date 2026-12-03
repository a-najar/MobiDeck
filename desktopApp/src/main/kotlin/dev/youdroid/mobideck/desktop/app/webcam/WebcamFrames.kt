package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.camera.CameraRelease
import dev.youdroid.mobideck.desktop.server.camera.MjpegHttp
import dev.youdroid.mobideck.desktop.server.camera.WebcamApi
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/**
 * The phone's frames for the "MobiDeck Webcam" window, decoded off the UI thread ([decodeContext],
 * `Dispatchers.Default` in the app). Only the newest frame waits for the decoder: frames that arrive
 * while a decode runs replace each other (skipped, never queued), so a slow decode never builds up
 * latency. Active between [start] and [stop] (the window's lifetime); the frame source is
 * [WebcamApi.subscribeFrames] plus [WebcamApi.latestFrame] for a window opened mid-stream.
 *
 * A frame is forgotten once no newer one arrived for [MjpegHttp.STALE_FRAME_MS] (the phone stalled:
 * the window waits again, as the reference's MJPEG page switches to its placeholder), and on
 * [clear]; a decode still running when [clear] is called never brings the old picture back.
 */
class WebcamFrames<T : Any>(
    private val api: WebcamApi,
    private val scope: CoroutineScope,
    private val decode: (ByteArray) -> T?,
    private val decodeContext: CoroutineContext = Dispatchers.Default,
    private val clock: Clock = SystemClock,
) {
    private val latest = MutableStateFlow<T?>(null)

    /** The newest decoded frame; null before the first one, after [stop] / [clear] and once it went stale. */
    val frame: StateFlow<T?> = latest.asStateFlow()

    private val lock = Any()

    /** Bumped by [start], [stop] and [clear]: a decode taken under an older epoch is not published. */
    private var epoch = 0
    private var job: Job? = null
    private var staleJob: Job? = null
    private var subscription: CameraRelease? = null
    private val pending = AtomicReference<ByteArray?>(null)

    val active: Boolean get() = synchronized(lock) { job != null }

    /** Subscribes and starts decoding (idempotent). */
    fun start(): Unit = synchronized(lock) {
        if (job != null) return
        epoch++
        pending.set(null)
        val wake = Channel<Unit>(Channel.CONFLATED)
        job = scope.launch(decodeContext) {
            for (signal in wake) {
                val taken = synchronized(lock) { pending.getAndSet(null)?.let { it to epoch } } ?: continue
                val image = runCatching { decode(taken.first) }.getOrNull() ?: continue // a corrupt JPEG is skipped
                synchronized(lock) { if (epoch == taken.second) publish(image) }
            }
        }
        subscription = api.subscribeFrames { jpeg ->
            pending.set(jpeg)
            wake.trySend(Unit)
        }
        // Opened mid-stream: show the last frame now unless a newer one already arrived or it is stale.
        api.latestFrame()
            ?.takeIf { clock.nowMillis() - it.at <= MjpegHttp.STALE_FRAME_MS }
            ?.let { frame -> if (pending.compareAndSet(null, frame.jpeg)) wake.trySend(Unit) }
    }

    /** Unsubscribes, stops decoding and forgets the frame (idempotent). */
    fun stop(): Unit = synchronized(lock) {
        epoch++
        subscription?.release()
        subscription = null
        job?.cancel()
        job = null
        forget()
    }

    /** The phone stopped: forget the last frame (and any not yet decoded) so a later stream never starts on a stale picture. */
    fun clear(): Unit = synchronized(lock) {
        epoch++
        forget()
    }

    // ---- under the lock ----

    private fun publish(image: T) {
        latest.value = image
        // No newer frame within the stale time: the phone stalled, the window waits again.
        staleJob?.cancel()
        val shown = epoch
        staleJob = scope.launch(decodeContext) {
            delay(MjpegHttp.STALE_FRAME_MS)
            synchronized(lock) { if (epoch == shown && latest.value === image) latest.value = null }
        }
    }

    private fun forget() {
        pending.set(null)
        staleJob?.cancel()
        staleJob = null
        latest.value = null
    }
}

/** Skia's JPEG decoder (no AWT, no ImageIO) into a fresh bitmap; null for bytes it can't decode. */
fun decodeJpeg(jpeg: ByteArray): ImageBitmap? =
    runCatching { Image.makeFromEncoded(jpeg).use { it.toComposeImageBitmap() } }.getOrNull()

/**
 * The window's decoder: JPEGs decoded into two native bitmaps that are reused frame after frame
 * (reallocated only when the size changes), so a 30 fps stream does not allocate ~3.7 MB of native
 * memory per frame that only the garbage collector would free. The bitmaps stay mutable, so Compose
 * copies the pixels when it draws one (never a use-after-free); the one being written is the one that
 * was published two frames ago. Not thread-safe: [WebcamFrames] calls it from its one decode loop.
 */
class ReusingJpegDecoder {
    private val buffers = arrayOfNulls<Bitmap>(2)
    private var next = 0

    fun decode(jpeg: ByteArray): ImageBitmap? = runCatching {
        Image.makeFromEncoded(jpeg).use { image ->
            val slot = next
            val target = buffers[slot]?.takeIf { it.width == image.width && it.height == image.height }
                ?: Bitmap().also { bitmap ->
                    check(bitmap.allocPixels(ImageInfo.makeN32(image.width, image.height, ColorAlphaType.PREMUL))) { "no memory for a frame" }
                    // The old one is left to the collector (rare: the size changed); it may still be on screen.
                    buffers[slot] = bitmap
                }
            if (!image.readPixels(target)) return@use null
            next = 1 - slot
            target.asComposeImageBitmap()
        }
    }.getOrNull()
}
