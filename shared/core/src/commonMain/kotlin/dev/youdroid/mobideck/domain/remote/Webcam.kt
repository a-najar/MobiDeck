package dev.youdroid.mobideck.domain.remote

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * PROTOCOL.md v1.5: what the Mac's camera consumers want from this phone. [want] is false while no
 * Mac app uses the camera, while another phone streams, and whenever we aren't connected.
 */
data class CameraDemand(val want: Boolean, val width: Int, val height: Int, val fps: Int) {
    companion object {
        /** Nobody wants the camera; the size is the protocol's default preference. */
        val NONE = CameraDemand(want = false, width = 1280, height = 720, fps = WebcamRules.MAX_FPS)
    }
}

enum class CameraFacing(val wire: String) {
    Front("front"),
    Back("back");

    fun flipped(): CameraFacing = if (this == Front) Back else Front
}

/** The wire limits of v1.5 camera frames. */
object WebcamRules {
    const val MAX_FPS = 30
    const val MAX_FRAME_BYTES = 1024 * 1024
    /** JPEG quality: a 720p frame stays well under the 1 MiB limit and a LAN's bandwidth. */
    const val JPEG_QUALITY = 70
    /** Never more than this many frames waiting in the socket's queue (latency beats completeness). */
    const val MAX_QUEUED_FRAMES = 2

    /** A frame the desktop will accept: non-empty JPEG (SOI marker FF D8), at most 1 MiB. */
    fun isSendable(jpeg: ByteArray): Boolean =
        jpeg.size in 2..MAX_FRAME_BYTES && jpeg[0] == SOI_FIRST && jpeg[1] == SOI_SECOND

    /** Backpressure: send only if, with this frame, at most [MAX_QUEUED_FRAMES] frames are queued. */
    fun canQueue(queuedBytes: Long, frameBytes: Int): Boolean =
        queuedBytes + frameBytes <= MAX_QUEUED_FRAMES.toLong() * frameBytes

    private const val SOI_FIRST = 0xFF.toByte()
    private const val SOI_SECOND = 0xD8.toByte()
}

/** What Webcam mode is doing; [WebcamPhase.Streaming] is the only phase with the camera open. */
sealed interface WebcamPhase {
    /** Not connected, or the desktop doesn't offer `camera` (older companion, not a Mac). */
    data object Unavailable : WebcamPhase

    /** The user hasn't granted the camera permission yet (or denied it). */
    data object NeedsPermission : WebcamPhase

    /** No Mac app is using the camera right now, or another phone is streaming. */
    data object Waiting : WebcamPhase

    /** The user pressed Stop; nothing is sent until they resume. */
    data object Paused : WebcamPhase

    /** The camera is open and frames go to the Mac at (up to) [demand]'s size and rate. */
    data class Streaming(val demand: CameraDemand) : WebcamPhase
}

/** Webcam mode's state machine as a pure function of its inputs. */
fun webcamPhase(available: Boolean, permissionGranted: Boolean, paused: Boolean, demand: CameraDemand): WebcamPhase = when {
    !available -> WebcamPhase.Unavailable
    !permissionGranted -> WebcamPhase.NeedsPermission
    paused -> WebcamPhase.Paused
    !demand.want -> WebcamPhase.Waiting
    else -> WebcamPhase.Streaming(demand)
}

/** Width × height of an outgoing frame, in pixels. */
data class FrameSize(val width: Int, val height: Int)

/**
 * The size to encode a camera image at: rotated upright by [rotationDegrees], then scaled down
 * (never up) to fit inside [demand]'s width × height, keeping the aspect ratio. A phone held in
 * portrait therefore sends portrait frames (the Mac letterboxes them).
 */
fun frameSize(sourceWidth: Int, sourceHeight: Int, rotationDegrees: Int, demand: CameraDemand): FrameSize {
    val quarterTurn = rotationDegrees.mod(FULL_TURN) % HALF_TURN != 0
    val width = if (quarterTurn) sourceHeight else sourceWidth
    val height = if (quarterTurn) sourceWidth else sourceHeight
    val scale = minOf(1.0, demand.width.toDouble() / width, demand.height.toDouble() / height)
    return FrameSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
}

private const val FULL_TURN = 360
private const val HALF_TURN = 180

/**
 * Keeps frames under the desktop's limit: at most [maxFps] frames in any [windowMs] window. The
 * window is a little longer than the desktop's one second so network jitter can't push a 31st
 * frame into the desktop's window (which it would drop). Thread-safe.
 */
class CameraFramePacer(maxFps: Int, private val windowMs: Long = DEFAULT_WINDOW_MS) {
    private val limit = maxFps.coerceIn(1, WebcamRules.MAX_FPS)
    private val sentAt = ArrayDeque<Long>()
    private val lock = SynchronizedObject()

    fun isDue(nowMs: Long): Boolean = synchronized(lock) {
        while (sentAt.isNotEmpty() && sentAt.first() <= nowMs - windowMs) sentAt.removeFirst()
        sentAt.size < limit
    }

    fun markSent(nowMs: Long) = synchronized(lock) {
        sentAt.addLast(nowMs)
    }

    private companion object {
        const val DEFAULT_WINDOW_MS = 1_050L
    }
}

/** Frames actually sent in the last second, for the status line. Thread-safe. */
class FrameRateMeter {
    private val sentAt = ArrayDeque<Long>()
    private val lock = SynchronizedObject()

    fun record(nowMs: Long) = synchronized(lock) {
        sentAt.addLast(nowMs)
        trim(nowMs)
    }

    fun framesPerSecond(nowMs: Long): Int = synchronized(lock) {
        trim(nowMs)
        sentAt.size
    }

    fun reset() = synchronized(lock) { sentAt.clear() }

    private fun trim(nowMs: Long) {
        while (sentAt.isNotEmpty() && sentAt.first() <= nowMs - WINDOW_MS) sentAt.removeFirst()
    }

    private companion object {
        const val WINDOW_MS = 1_000L
    }
}

/**
 * The path from the camera to the socket, for one streaming session. The analyzer (a background
 * thread) asks [wantsFrame] before it spends time encoding, then hands the JPEG to [deliver].
 * [nowMs] must be the same clock the [meter] is read with. [onAttempt] runs after every delivery
 * attempt (sent or dropped), so a status line can refresh without a timer of its own.
 */
class WebcamFrameGate(
    private val send: (ByteArray) -> Boolean,
    maxFps: Int,
    private val meter: FrameRateMeter,
    private val nowMs: () -> Long,
    private val onAttempt: () -> Unit = {},
) {
    private val pacer = CameraFramePacer(maxFps)

    fun wantsFrame(): Boolean = pacer.isDue(nowMs())

    /** True when the frame went out; false when it was too big or the socket is backed up (dropped). */
    fun deliver(jpeg: ByteArray): Boolean {
        val sent = WebcamRules.isSendable(jpeg) && send(jpeg)
        if (sent) {
            val now = nowMs()
            pacer.markSent(now)
            meter.record(now)
        }
        onAttempt()
        return sent
    }
}
