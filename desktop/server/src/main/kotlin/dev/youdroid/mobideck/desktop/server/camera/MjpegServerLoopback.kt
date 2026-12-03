// v1.5 webcam, "OBS route" (port of desktop-companion/src/camera/mjpeg-server.ts): the phone's video
// as a local MJPEG stream, so OBS (Browser Source, or Window Capture of the Webcam window) can turn
// it into a virtual camera for Zoom, Meet, FaceTime.
//
//   GET /webcam.mjpg  multipart/x-mixed-replace; each part is one phone JPEG exactly as received
//   GET /webcam       a black page that shows the stream letterboxed (OBS Browser Source, 1280×720)
//
// Loopback only: binds 127.0.0.1 (never 0.0.0.0) and answers 403 to any non-loopback Host header
// (DNS rebinding). The stream also answers 403 to a request a browser marks as coming from another
// site (`Sec-Fetch-Site: cross-site` / `same-site`, or a foreign `Origin`), so a web page can't hold
// viewer slots or switch the phone's camera on by embedding it; the pixels were never readable
// cross-origin anyway. OBS, curl and our own page are unaffected. At most 4 streams at once (503 beyond). A
// viewer that can't keep up loses frames; nothing is queued past ~1 MiB for it. Every connected
// stream viewer is camera demand. While no fresh frame exists (no phone, or none for over 1.5 s)
// viewers get a calm placeholder JPEG about once a second.
//
// Each connection costs a blocked thread (Node's costs none), so: the request head must arrive in
// full within 10 s (a total deadline, not per read), at most 8 connections may be waiting for their
// head (more are closed at once), and all of the server's blocking I/O runs on its own bounded slice
// of the IO pool, so a local process holding connections open can't starve the rest of the companion.
package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Repeats an action (the placeholder check); tests pass a manual ticker. */
fun interface MjpegTicker {
    fun every(intervalMs: Long, action: () -> Unit): CameraRelease
}

/**
 * Starts [LoopbackMjpegServer]s: the production [MjpegServerStarter]. [placeholder] is read at each
 * start (a missing resource fails the start, which only costs the OBS route).
 */
class LoopbackMjpegServerStarter(
    private val placeholder: () -> ByteArray,
    private val logger: ServerLogger,
    private val clock: Clock = SystemClock,
    /** Null: a coroutine ticker on [ioDispatcher]. */
    private val ticker: MjpegTicker? = null,
    private val maxViewers: Int = MjpegHttp.MAX_STREAM_VIEWERS,
    private val maxQueuedBytes: Long = MjpegHttp.MAX_QUEUED_VIEWER_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val headTimeoutMs: Int = MjpegHttp.REQUEST_HEAD_TIMEOUT_MS,
    private val maxPendingHeads: Int = MjpegHttp.MAX_PENDING_HEADS,
) : MjpegServerStarter {
    override suspend fun start(feed: CameraFeed, port: Int): MjpegServer = withContext(ioDispatcher) {
        LoopbackMjpegServer(feed, placeholder(), logger, port, clock, ticker, maxViewers, maxQueuedBytes, ioDispatcher, headTimeoutMs, maxPendingHeads)
    }

    companion object {
        /** The placeholder bundled from `desktop-companion/assets/webcam-placeholder.jpg` by `processResources`. */
        const val PLACEHOLDER_RESOURCE = "/dev/youdroid/mobideck/desktop/server/camera/webcam-placeholder.jpg"

        fun bundledPlaceholder(): ByteArray =
            LoopbackMjpegServerStarter::class.java.getResourceAsStream(PLACEHOLDER_RESOURCE)?.use { it.readBytes() }
                ?: throw IOException("the webcam placeholder image is missing")
    }
}

/**
 * The loopback MJPEG server. The constructor binds (blocking: call it off the UI thread) and throws
 * when the port is taken. Blocking socket I/O runs on [ioDispatcher]: an accept loop, one reader per
 * connection and one writer per stream viewer; frame delivery never blocks the caller.
 */
class LoopbackMjpegServer(
    private val feed: CameraFeed,
    private val placeholderJpeg: ByteArray,
    private val logger: ServerLogger,
    requestedPort: Int,
    private val clock: Clock = SystemClock,
    ticker: MjpegTicker? = null,
    private val maxViewers: Int = MjpegHttp.MAX_STREAM_VIEWERS,
    private val maxQueuedBytes: Long = MjpegHttp.MAX_QUEUED_VIEWER_BYTES,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val headTimeoutMs: Int = MjpegHttp.REQUEST_HEAD_TIMEOUT_MS,
    private val maxPendingHeads: Int = MjpegHttp.MAX_PENDING_HEADS,
) : MjpegServer {
    // Its own slice of the IO pool: per viewer a drain reader and a writer, the connections waiting for
    // their head, plus the accept loop, the ticker and a few short answers (403/404/503).
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher.limitedParallelism(maxViewers * 2 + maxPendingHeads + EXTRA_THREADS))
    private val listener = ServerSocket().apply {
        // As libuv does for Node's listen: a restart can rebind past old connections in TIME_WAIT, while a
        // second listener on the same address still fails (that needs SO_REUSEPORT, never set here).
        reuseAddress = true
        try {
            bind(InetSocketAddress(InetAddress.getByName(CameraPorts.LOOPBACK_HOST), requestedPort))
        } catch (e: IOException) {
            runCatching { close() }
            throw e
        }
    }
    override val port: Int = listener.localPort
    override val pageUrl: String = "http://${CameraPorts.LOOPBACK_HOST}:$port${MjpegHttp.PAGE_PATH}"
    override val streamUrl: String = "http://${CameraPorts.LOOPBACK_HOST}:$port${MjpegHttp.STREAM_PATH}"

    private val viewers = CopyOnWriteArraySet<Viewer>()
    private val sockets = CopyOnWriteArraySet<Socket>()
    private val dropped = AtomicLong()
    private val closed = AtomicBoolean(false)
    private val pendingHeads = AtomicInteger()

    /** Guards viewer admission against [close]: a viewer is either in [viewers] before close walks it, or refused. */
    private val admission = Any()

    private val unsubscribeFrames = feed.subscribeFrames { jpeg -> viewers.forEach { it.sendPart(jpeg) } }
    private val stopTicker = (ticker ?: coroutineTicker()).every(MjpegHttp.PLACEHOLDER_TICK_MS) { placeholderTick() }
    private val acceptJob = scope.launch { acceptLoop() }

    init {
        logger.info("Webcam: local stream for OBS at $pageUrl (loopback only).")
    }

    override fun viewers(): Int = viewers.size

    override fun droppedFrames(): Long = dropped.get()

    override suspend fun close() {
        if (!synchronized(admission) { closed.compareAndSet(false, true) }) return
        stopTicker.release()
        unsubscribeFrames.release()
        runCatching { listener.close() }
        // Iterate the copy-on-write sets directly: their iterators are snapshots. `toList()` reads the
        // size first and then iterates, which throws when a viewer leaves in between.
        for (viewer in viewers) viewer.release()
        for (socket in sockets) runCatching { socket.close() }
        acceptJob.cancelAndJoin()
        scope.cancel()
    }

    private fun coroutineTicker() = MjpegTicker { intervalMs, action ->
        val job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                action()
            }
        }
        CameraRelease { job.cancel() }
    }

    private fun fresh(): ByteArray? {
        val latest = feed.latestFrame() ?: return null
        return latest.jpeg.takeIf { clock.nowMillis() - latest.at <= MjpegHttp.STALE_FRAME_MS }
    }

    private fun placeholderTick() {
        if (fresh() != null) return
        val now = clock.nowMillis()
        for (viewer in viewers) {
            if (now - viewer.placeholderAt >= MjpegHttp.PLACEHOLDER_INTERVAL_MS - PLACEHOLDER_SLACK_MS) viewer.sendPlaceholder()
        }
    }

    private fun acceptLoop() {
        while (!listener.isClosed) {
            val socket = try {
                listener.accept()
            } catch (_: IOException) {
                return
            }
            // Registered first, then checked: a close() that ran in between either sees the socket in
            // [sockets] (and closes it) or has set [closed] before this check.
            sockets += socket
            if (closed.get()) {
                sockets -= socket
                runCatching { socket.close() }
                return
            }
            if (pendingHeads.incrementAndGet() > maxPendingHeads) {
                // Too many connections that haven't said what they want yet: this one waits for nothing.
                pendingHeads.decrementAndGet()
                sockets -= socket
                runCatching { socket.close() }
                continue
            }
            val headPending = AtomicBoolean(true)
            val headDone = { if (headPending.compareAndSet(true, false)) pendingHeads.decrementAndGet() }
            scope.launch {
                try {
                    serve(socket, headDone)
                } catch (_: IOException) {
                    // A client error (malformed head, reset, head deadline): drop the connection (Node's `clientError`).
                }
            }.invokeOnCompletion {
                // Also runs when the scope was cancelled before the coroutine started (close() racing an accept).
                headDone()
                sockets -= socket
                runCatching { socket.close() }
            }
        }
    }

    /** One connection, one request (`Connection: close`); a stream viewer stays until it disconnects. */
    private fun serve(socket: Socket, headDone: () -> Unit) {
        val deadlined = DeadlineInputStream(socket, System.nanoTime() + headTimeoutMs * NANOS_PER_MS)
        val input = BufferedInputStream(deadlined)
        val request = readRequestHead(input)
        deadlined.deadline = null
        headDone()
        socket.soTimeout = 0
        val out = BufferedOutputStream(socket.getOutputStream())
        val head = request.method == "HEAD"
        when {
            !isLoopbackHost(request.headers["host"], port) -> out.writePlain(403, "Forbidden.", head)
            request.path == MjpegHttp.STREAM_PATH && isCrossSiteRequest(request.headers, port) ->
                out.writePlain(403, "Forbidden.", head)
            request.method != "GET" && !head ->
                out.writePlain(405, "Method not allowed.", head, listOf("Allow" to "GET, HEAD"))
            request.path == MjpegHttp.STREAM_PATH -> serveStream(socket, input, out, head)
            request.path == MjpegHttp.PAGE_PATH || request.path == "${MjpegHttp.PAGE_PATH}/" -> servePage(out, head)
            else -> out.writePlain(404, "Not found.", head)
        }
    }

    private fun servePage(out: BufferedOutputStream, head: Boolean) {
        val page = webcamPageHtml(port)
        val body = page.html.encodeToByteArray()
        val headers = listOf(
            "Content-Type" to "text/html; charset=utf-8",
            "Content-Security-Policy" to page.csp,
            "Cache-Control" to "no-store",
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "Connection" to "close",
        )
        if (head) out.writeResponse(200, headers + ("Content-Length" to body.size.toString())) else out.writeResponse(200, headers, body)
    }

    private fun serveStream(socket: Socket, input: BufferedInputStream, out: BufferedOutputStream, head: Boolean) {
        val viewer = synchronized(admission) {
            if (closed.get() || viewers.size >= maxViewers || head) null else Viewer(socket).also { viewers += it }
        }
        if (viewer == null && closed.get()) return
        if (viewer == null) {
            // A HEAD request only gets the headers: it is never a viewer, so it is never demand.
            if (head && viewers.size < maxViewers) out.writeResponse(200, STREAM_HEADERS) else out.writePlain(503, "At most $maxViewers viewers at once.", head, RETRY_AFTER)
            return
        }
        try {
            out.writeResponse(200, STREAM_HEADERS)
            socket.tcpNoDelay = true
            viewer.begin(out)
            // Show something right away: the latest frame if there is fresh video, else the placeholder.
            val first = fresh()
            if (first != null) viewer.sendPart(first) else viewer.sendPlaceholder()
            // Wait for the viewer to go away (EOF or reset); whatever it sends is ignored.
            val sink = ByteArray(DRAIN_BUFFER_BYTES)
            while (input.read(sink) >= 0) Unit
        } finally {
            viewer.release()
        }
    }

    /** One stream client: a local camera consumer with a bounded part queue and its own writer. */
    private inner class Viewer(private val socket: Socket) {
        @Volatile var placeholderAt: Long = Long.MIN_VALUE / 2
        private val queue = ConcurrentLinkedQueue<Array<ByteArray>>()
        private val queuedBytes = AtomicLong()
        private val wake = Channel<Unit>(Channel.CONFLATED)
        private val released = AtomicBoolean(false)
        private var consumer: CameraRelease? = null

        /** Registers the demand and starts writing (after the response headers went out). */
        fun begin(out: BufferedOutputStream) {
            synchronized(this) {
                if (released.get() || closed.get()) return
                consumer = feed.addLocalConsumer(LocalCameraConsumer.Viewer)
            }
            scope.launch { writeLoop(out) }
        }

        fun sendPlaceholder() {
            placeholderAt = clock.nowMillis()
            sendPart(placeholderJpeg)
        }

        /** Queues one multipart part, or skips it while this viewer is backed up (nothing more is queued). */
        fun sendPart(jpeg: ByteArray): Boolean {
            if (released.get()) return false
            if (queuedBytes.get() > maxQueuedBytes) {
                dropped.incrementAndGet()
                return false
            }
            val part = arrayOf(partHeader(jpeg.size), jpeg, CRLF)
            queue += part
            queuedBytes.addAndGet(part.sumOf { it.size.toLong() })
            wake.trySend(Unit)
            return true
        }

        fun release() {
            synchronized(this) {
                if (!released.compareAndSet(false, true)) return
                consumer?.release()
            }
            viewers -= this
            wake.close()
            runCatching { socket.close() }
        }

        private suspend fun writeLoop(out: BufferedOutputStream) {
            try {
                for (signal in wake) {
                    while (true) {
                        val part = queue.poll() ?: break
                        part.forEach(out::write)
                        out.flush()
                        queuedBytes.addAndGet(-part.sumOf { it.size.toLong() })
                    }
                }
            } catch (_: IOException) {
                release()
            }
        }
    }

    private companion object {
        const val PLACEHOLDER_SLACK_MS = 50L
        const val DRAIN_BUFFER_BYTES = 4 * 1024

        /** Threads beyond viewers and pending heads: the accept loop, the ticker and short answers. */
        const val EXTRA_THREADS = 4
        val RETRY_AFTER = listOf("Retry-After" to "5")
        val STREAM_HEADERS = listOf(
            "Content-Type" to "multipart/x-mixed-replace; boundary=${MjpegHttp.BOUNDARY}",
            "Cache-Control" to "no-store, no-cache, must-revalidate",
            "Pragma" to "no-cache",
            "Connection" to "close",
            "X-Content-Type-Options" to "nosniff",
        )
    }
}

/**
 * The socket's input with a total deadline: before each read the socket timeout is set to the time
 * that is left, so a client dripping one byte at a time still runs out of time. [deadline] null = no limit.
 */
private class DeadlineInputStream(private val socket: Socket, /** [System.nanoTime] based. */ @Volatile var deadline: Long?) : InputStream() {
    private val input = socket.getInputStream()

    override fun read(): Int {
        arm()
        return input.read()
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        arm()
        return input.read(b, off, len)
    }

    override fun available(): Int = input.available()

    override fun close() = input.close()

    private fun arm() {
        val end = deadline ?: return
        val leftMs = (end - System.nanoTime()) / NANOS_PER_MS
        if (leftMs <= 0) throw SocketTimeoutException("request head deadline passed")
        socket.soTimeout = leftMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

private const val NANOS_PER_MS = 1_000_000L
