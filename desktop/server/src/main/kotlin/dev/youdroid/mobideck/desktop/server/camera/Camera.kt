// v1.5 Webcam relay (phase 5): JPEG frames from the phone -> loopback client to the Camera
// Extension (127.0.0.1:7719) and the MJPEG server for OBS (127.0.0.1:7720, Host check, 4 viewers,
// drop-not-queue). Reference: desktop-companion/src/camera (service.ts, relay-client.ts,
// mjpeg-server.ts) and the camera parts of src/server.ts. This file holds the data types and ports
// the phase-5 agents code against; see docs/desktop-compose-plan.md "Phase 5 — division of work".
package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.ServerMessages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ---- data (protocol.ts "v1.5 camera", service.ts) ----

/** What the Mac's camera consumers want; `want = false` means "don't stream" (protocol.ts `CameraDemand`). */
data class CameraDemand(val want: Boolean, val width: Int, val height: Int, val fps: Int) {
    fun toMessage(): ServerMessage.CameraDemandDto = ServerMessage.CameraDemandDto(want, width, height, fps)

    companion object {
        /** Nobody is using the camera; the size is the default preference (1280×720 @ 30): `NO_CAMERA_DEMAND`. */
        val NONE = CameraDemand(
            want = false,
            width = ServerMessages.DEFAULT_CAMERA_WIDTH,
            height = ServerMessages.DEFAULT_CAMERA_HEIGHT,
            fps = ServerMessages.DEFAULT_CAMERA_FPS,
        )

        /** What local consumers (Webcam window, stream viewers) ask the phone for (service.ts `LOCAL_CAMERA_DEMAND`). */
        val LOCAL = NONE.copy(want = true)
    }
}

/** The phone camera in use (`cameraStatus.facing`). */
enum class CameraFacing(val wire: String) {
    Front("front"),
    Back("back"),
    ;

    companion object {
        fun fromWire(value: String): CameraFacing? = entries.firstOrNull { it.wire == value }
    }
}

/** The phone that streams (service.ts `CameraSource`). */
data class CameraSource(val deviceName: String, val facing: CameraFacing)

/** A consumer on this Mac other than the extension (service.ts `LocalCameraConsumer`). */
enum class LocalCameraConsumer { Window, Viewer }

/** Everything the window's Webcam card shows. No secrets, no frame data (service.ts `CameraStatus`). */
data class CameraStatus(
    val extensionConnected: Boolean = false,
    /** The effective demand phones follow (the union of all consumers). */
    val demand: CameraDemand = CameraDemand.NONE,
    /** True while the extension itself asks for video. */
    val extensionWants: Boolean = false,
    /** True while the desktop's Webcam window is open. */
    val windowOpen: Boolean = false,
    /** Clients connected to the loopback MJPEG stream. */
    val streamViewers: Int = 0,
    /** The loopback page for OBS (`http://127.0.0.1:<port>/webcam`), or null while the stream server isn't listening. */
    val streamUrl: String? = null,
    val streaming: CameraSource? = null,
    /** Frames accepted from the streaming phone in the last second. */
    val fps: Int = 0,
)

/** The latest phone frame, for consumers that join mid-stream (service.ts `LatestFrame`). Never copied: do not mutate. */
class LatestFrame(val jpeg: ByteArray, /** When it arrived (the service's clock, ms). */ val at: Long)

/** The camera's protocol limits (protocol.ts "v1.5 camera"); the session layer enforces them. */
object CameraLimits {
    /** A binary frame from the streaming phone is one JPEG of at most this many bytes (larger: dropped + error). */
    const val MAX_CAMERA_FRAME_BYTES = 1024 * 1024

    /** Frames above this rate are dropped silently (`cameraFrameLimiter`); also the cap of a demand's fps. */
    const val MAX_CAMERA_FPS = 30

    /** Hard WebSocket payload cap while `camera` is advertised; frames between 1 and 2 MiB are dropped with an error. */
    const val MAX_BINARY_FRAME_BYTES = 2 * 1024 * 1024

    /** `cameraStatus` messages per second (`cameraStatusLimiter`; excess dropped quietly). */
    const val MAX_CAMERA_STATUS_PER_SECOND = 10

    /** At most one camera-frame error per this many ms per session. */
    const val FRAME_ERROR_INTERVAL_MS = 1_000L

    /** protocol.ts `isJpeg`: a binary message starting FF D8 is a camera frame (MDX1 frames start "MDX1"). */
    fun isJpeg(frame: ByteArray): Boolean = frame.size >= 2 && frame[0] == 0xFF.toByte() && frame[1] == 0xD8.toByte()
}

/** Where the camera's loopback sockets live (relay-client.ts / mjpeg-server.ts `…PortFromEnv`). */
data class CameraPorts(
    /** The Camera Extension's loopback server: the companion only ever CONNECTS there, never listens. */
    val extension: Int = DEFAULT_EXTENSION_PORT,
    /** The MJPEG stream + page for OBS (127.0.0.1 only). 0 = an ephemeral port (tests). */
    val mjpeg: Int = DEFAULT_MJPEG_PORT,
) {
    companion object {
        const val DEFAULT_EXTENSION_PORT = 7719
        const val DEFAULT_MJPEG_PORT = 7720
        const val LOOPBACK_HOST = "127.0.0.1"

        /** `MOBIDECK_CAMERA_PORT` / `MOBIDECK_WEBCAM_HTTP_PORT` override the defaults (invalid values are ignored). */
        fun fromEnv(env: (String) -> String? = System::getenv): CameraPorts = CameraPorts(
            extension = port(env("MOBIDECK_CAMERA_PORT")) ?: DEFAULT_EXTENSION_PORT,
            mjpeg = port(env("MOBIDECK_WEBCAM_HTTP_PORT")) ?: DEFAULT_MJPEG_PORT,
        )

        /** JS `Number(raw)` + `Number.isInteger` + 1..65535, as the reference parses it. */
        private fun port(raw: String?): Int? {
            val text = raw?.trim()?.takeIf { NUMERIC.matches(it) } ?: return null
            val number = text.toDoubleOrNull() ?: return null
            if (number != Math.floor(number) || number < 1 || number > MAX_PORT) return null
            return number.toInt()
        }

        private const val MAX_PORT = 65535
        private val NUMERIC = Regex("[0-9.eE+-]+")
    }
}

// ---- ports ----

/** Ends a subscription or a consumer registration. Idempotent. */
fun interface CameraRelease {
    fun release()
}

/** What the loopback MJPEG server (and the Webcam window) need from the service (service.ts `CameraFeed`). */
interface CameraFeed {
    /** Each accepted JPEG, as the phone sent it (never copied: don't mutate). Called on the caller's thread: don't block. */
    fun subscribeFrames(listener: (ByteArray) -> Unit): CameraRelease

    /** The last frame while a phone streams; null when none does. */
    fun latestFrame(): LatestFrame?

    /** Registers a local consumer (adds demand). The returned release is idempotent. */
    fun addLocalConsumer(kind: LocalCameraConsumer): CameraRelease
}

/**
 * The pure camera service (service.ts `CameraService`): between the phones (who streams, which
 * camera) and the consumers (extension, Webcam window, MJPEG viewers). Thread-safe and non-blocking:
 * sessions call [frame] from their read loops.
 */
interface CameraService : CameraFeed {
    /** The effective demand (the union of the extension and local consumers); changes only when it really changes. */
    val demand: StateFlow<CameraDemand>

    /** What the window shows; the fps part refreshes at most about once a second while frames flow. */
    val status: StateFlow<CameraStatus>

    /** The phone that now streams (replaces any previous one). */
    fun streamStarted(source: CameraSource)

    fun streamStopped()

    /** One accepted JPEG frame from the streaming phone. False if no consumer took it. */
    fun frame(jpeg: ByteArray): Boolean

    /** The loopback stream page for the window's card (null: not listening). */
    fun setStreamUrl(url: String?)

    /** Stops listening to the extension link and closes it. */
    fun close()
}

/** The extension link's state (relay-client.ts `connected` + `demand()`); `demand.want` is false while disconnected. */
data class ExtensionLinkState(val connected: Boolean = false, val demand: CameraDemand = CameraDemand.NONE)

/**
 * The companion's side of the loopback link to the macOS Camera Extension (relay-client.ts
 * `CameraRelayClient`). The extension is the server; implementations only connect (127.0.0.1, back-off
 * 1 s → 10 s forever while started) and never listen on its port.
 */
interface CameraExtensionLink {
    /** Connected + the extension's latest demand; emits only on change. */
    val state: StateFlow<ExtensionLinkState>

    /** Tells the extension which phone is streaming (null: none). Re-sent after every reconnect. */
    fun setSource(name: String?)

    /** Forwards one JPEG byte for byte. False when not connected or the socket is backed up (frame dropped). Never blocks. */
    fun sendFrame(jpeg: ByteArray): Boolean

    /** Starts connecting (idempotent). */
    fun start()

    /** Disconnects and stops reconnecting; the state goes back to disconnected / [CameraDemand.NONE]. */
    fun close()
}

/** No extension (tests, or the camera not wired yet): never connects, drops every frame. */
class NoCameraExtensionLink : CameraExtensionLink {
    override val state: StateFlow<ExtensionLinkState> = MutableStateFlow(ExtensionLinkState()).asStateFlow()

    override fun setSource(name: String?) = Unit

    override fun sendFrame(jpeg: ByteArray): Boolean = false

    override fun start() = Unit

    override fun close() = Unit
}

/** The loopback MJPEG server for OBS (mjpeg-server.ts `WebcamHttpServer`). */
interface MjpegServer {
    val port: Int

    /** `http://127.0.0.1:<port>/webcam` (the page for OBS Browser Source). */
    val pageUrl: String

    /** `http://127.0.0.1:<port>/webcam.mjpg`. */
    val streamUrl: String

    fun viewers(): Int

    /** Frames skipped for backed-up viewers since start (diagnostics and tests). */
    fun droppedFrames(): Long

    suspend fun close()
}

/**
 * Starts the MJPEG server on `127.0.0.1:[port]` over [feed] (each viewer is a local consumer).
 * Throws when the port is taken: the caller logs it and goes on without the OBS route (companion.ts).
 */
fun interface MjpegServerStarter {
    suspend fun start(feed: CameraFeed, port: Int): MjpegServer
}

/**
 * The camera's OS edges (`CompanionEdges.camera`; null = no `camera` feature, i.e. not macOS).
 * [extensionLink] creates a NOT started link; [mjpeg] null = no OBS stream.
 */
class CameraEdges(
    val ports: CameraPorts = CameraPorts(),
    val extensionLink: (port: Int) -> CameraExtensionLink = { NoCameraExtensionLink() },
    val mjpeg: MjpegServerStarter? = null,
)

/** The window's view of the camera (companion.ts `cameraStatus` / `setWebcamWindowOpen` + the frames for the Webcam window). */
interface WebcamApi {
    /** Null = no camera (not macOS, or the server isn't running): the Status screen shows no Webcam card. */
    val status: StateFlow<CameraStatus?>

    /** The "MobiDeck Webcam" window opened / closed: an open window is camera demand. Idempotent per state. */
    fun setWindowOpen(open: Boolean)

    /** Each accepted JPEG while the window is open (it draws the latest, letterboxed). Never blocks. */
    fun subscribeFrames(listener: (ByteArray) -> Unit): CameraRelease

    fun latestFrame(): LatestFrame?
}

/** No camera: no card, no frames. */
object NoWebcamApi : WebcamApi {
    override val status: StateFlow<CameraStatus?> = MutableStateFlow<CameraStatus?>(null).asStateFlow()

    override fun setWindowOpen(open: Boolean) = Unit

    override fun subscribeFrames(listener: (ByteArray) -> Unit): CameraRelease = CameraRelease {}

    override fun latestFrame(): LatestFrame? = null
}
