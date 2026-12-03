// v1.5 camera: the companion's side of the loopback link to the macOS Camera Extension
// (port of desktop-companion/src/camera/relay-client.ts).
//
// The EXTENSION is the server (127.0.0.1:7719); the companion only ever connects as a client and
// never listens on that port. While started it reconnects forever with back-off 1 s → 10 s, so the
// extension can be installed, enabled or restarted at any time. Frames are forwarded byte for byte
// (never re-encoded) and dropped when the socket is backed up, so a slow consumer costs frames,
// not memory.
package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Schedules the next reconnect attempt (relay-client.ts `RelayTimers`); tests pass a manual clock. */
fun interface ReconnectTimer {
    /** Runs [action] once after [delayMs]; the returned release cancels it. */
    fun schedule(delayMs: Long, action: () -> Unit): CameraRelease
}

/**
 * [CameraExtensionLink] over a loopback TCP socket. Blocking socket I/O runs on [ioDispatcher]
 * (one reader and one writer coroutine per connection); no public method blocks.
 */
class SocketCameraExtensionLink(
    /** The extension's port (7719 in production; tests use a fake extension on an ephemeral port). */
    private val port: Int,
    private val logger: ServerLogger,
    /** Null: real coroutine timers on [ioDispatcher]. */
    timer: ReconnectTimer? = null,
    /** Opens a connected socket to `host:port`; throws when nothing listens. */
    private val connect: (host: String, port: Int) -> Socket = ::connectLoopback,
    private val minReconnectMs: Long = MIN_RECONNECT_MS,
    private val maxReconnectMs: Long = MAX_RECONNECT_MS,
    private val maxQueuedBytes: Long = MAX_QUEUED_RELAY_BYTES,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CameraExtensionLink {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val timer: ReconnectTimer = timer ?: ReconnectTimer { delayMs, action ->
        val job = scope.launch {
            delay(delayMs)
            action()
        }
        CameraRelease { job.cancel() }
    }
    private val mutableState = MutableStateFlow(ExtensionLinkState())
    override val state: StateFlow<ExtensionLinkState> = mutableState.asStateFlow()

    // Guarded by `lock`.
    private val lock = Any()
    private var running = false
    private var attempting = false
    private var current: Connection? = null
    private var source: String? = null
    private var failures = 0
    private var retry: CameraRelease? = null
    private var everConnected = false

    override fun setSource(name: String?) {
        synchronized(lock) {
            if (name == source) return
            source = name
            current?.enqueue(CameraRelayFraming.source(name))
        }
    }

    override fun sendFrame(jpeg: ByteArray): Boolean {
        val connection = synchronized(lock) { current } ?: return false
        return connection.offerFrame(jpeg)
    }

    override fun start() {
        synchronized(lock) {
            if (running) return
            running = true
        }
        attempt()
    }

    override fun close() {
        val (connection, wasConnected) = synchronized(lock) {
            running = false
            retry?.release()
            retry = null
            val connection = current
            current = null
            val wasConnected = mutableState.value.connected
            mutableState.value = ExtensionLinkState()
            connection to wasConnected
        }
        connection?.close()
        if (everConnected && wasConnected) logger.info("Webcam: closed the camera extension connection.")
    }

    private fun attempt() {
        synchronized(lock) {
            if (!running || attempting) return
            attempting = true
        }
        scope.launch { connectAndServe() }
    }

    /** One connection's life: connect, hello + source, read demand until it ends, then schedule the next attempt. */
    private fun connectAndServe() {
        val socket = try {
            connect(CameraPorts.LOOPBACK_HOST, port)
        } catch (_: IOException) {
            null // routine: the extension isn't running
        }
        val connection = socket?.let(::attach)
        if (connection == null) {
            socket?.let { runCatching { it.close() } }
        } else {
            try {
                readDemand(connection)
            } finally {
                detach(connection)
            }
        }
        synchronized(lock) { attempting = false }
        scheduleReconnect()
    }

    private fun attach(socket: Socket): Connection? {
        synchronized(lock) {
            if (!running) return null
            val connection = Connection(socket)
            failures = 0
            connection.enqueue(CameraRelayFraming.hello())
            connection.enqueue(CameraRelayFraming.source(source))
            current = connection
            everConnected = true
            mutableState.value = mutableState.value.copy(connected = true)
            logger.info("Webcam: connected to the MobiDeck camera extension (127.0.0.1:$port).")
            return connection
        }
    }

    private fun detach(connection: Connection) {
        synchronized(lock) {
            if (current === connection) {
                current = null
                if (mutableState.value.connected) logger.info("Webcam: the camera extension disconnected; retrying in the background.")
                // Nobody can be using a camera we aren't connected to.
                mutableState.value = ExtensionLinkState()
            }
        }
        connection.close()
    }

    private fun readDemand(connection: Connection) {
        val decoder = CameraRelayDecoder()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        try {
            val input = connection.socket.getInputStream()
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return
                for (frame in decoder.push(buffer, 0, n)) {
                    if (frame.type != CameraRelayFrameType.DEMAND) continue // unknown types are ignored (forward-compatible)
                    val next = CameraRelayFraming.parseDemand(frame.payload, CameraDemand.NONE)
                    if (next == null) {
                        logger.warn("Webcam: ignored a malformed demand message from the camera extension.")
                        continue
                    }
                    synchronized(lock) { if (current === connection) mutableState.value = mutableState.value.copy(demand = next) }
                }
            }
        } catch (e: CameraRelayFramingException) {
            logger.warn("Webcam: ${e.message}; closing the extension connection.")
        } catch (_: IOException) {
            // Closed by either side; the caller reconnects.
        }
    }

    private fun scheduleReconnect() {
        synchronized(lock) {
            if (!running || retry != null) return
            val delayMs = reconnectDelayMs(failures, minReconnectMs, maxReconnectMs)
            failures++
            retry = timer.schedule(delayMs) {
                synchronized(lock) { retry = null }
                attempt()
            }
        }
    }

    /** One open socket and its writer: a FIFO of whole frames, so a frame's header and JPEG are never split by a control message. */
    private inner class Connection(val socket: Socket) {
        private val queue = ConcurrentLinkedQueue<Array<ByteArray>>()
        private val queuedBytes = AtomicLong()
        private val wake = Channel<Unit>(Channel.CONFLATED)

        init {
            scope.launch { writeLoop() }
        }

        fun enqueue(vararg parts: ByteArray) {
            queue += arrayOf(*parts)
            queuedBytes.addAndGet(parts.sumOf { it.size.toLong() })
            wake.trySend(Unit)
        }

        /** Header + JPEG as-is, unless more than [maxQueuedBytes] would be waiting (relay-client.ts `sendFrame`). */
        fun offerFrame(jpeg: ByteArray): Boolean {
            synchronized(this) {
                if (socket.isClosed || queuedBytes.get() + jpeg.size > maxQueuedBytes) return false
                enqueue(CameraRelayFraming.header(CameraRelayFrameType.JPEG, jpeg.size), jpeg)
                return true
            }
        }

        fun close() {
            wake.close()
            runCatching { socket.close() }
        }

        private suspend fun writeLoop() {
            try {
                val out = BufferedOutputStream(socket.getOutputStream(), WRITE_BUFFER_BYTES)
                for (signal in wake) {
                    while (true) {
                        val parts = queue.poll() ?: break
                        parts.forEach(out::write)
                        out.flush()
                        queuedBytes.addAndGet(-parts.sumOf { it.size.toLong() })
                    }
                }
            } catch (_: IOException) {
                runCatching { socket.close() } // the reader sees it and the link reconnects
            }
        }
    }

    companion object {
        const val MIN_RECONNECT_MS = 1_000L
        const val MAX_RECONNECT_MS = 10_000L

        /** Bytes allowed to wait for the socket before frames are dropped (~2 large frames). */
        const val MAX_QUEUED_RELAY_BYTES = 2L * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 2_000
        private const val READ_BUFFER_BYTES = 64 * 1024
        private const val WRITE_BUFFER_BYTES = 64 * 1024
        private const val MAX_DOUBLINGS = 16

        /** 1 s, 2 s, 4 s, 8 s, 10 s, 10 s … */
        fun reconnectDelayMs(failures: Int, minMs: Long = MIN_RECONNECT_MS, maxMs: Long = MAX_RECONNECT_MS): Long =
            minOf(maxMs, minMs shl failures.coerceIn(0, MAX_DOUBLINGS))

        /** A TCP connection to `host:port` (only ever 127.0.0.1 here), Nagle off. */
        fun connectLoopback(host: String, port: Int): Socket = Socket().apply {
            try {
                tcpNoDelay = true
                connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                runCatching { close() }
                throw e
            }
        }
    }
}
