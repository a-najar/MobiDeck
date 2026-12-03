package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.camera.CameraDemand
import dev.youdroid.mobideck.desktop.server.camera.CameraExtensionLink
import dev.youdroid.mobideck.desktop.server.camera.CameraFeed
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayDecoder
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayFrame
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayFrameType
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayFraming
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayFramingException
import dev.youdroid.mobideck.desktop.server.camera.CameraRelease
import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import dev.youdroid.mobideck.desktop.server.camera.ExtensionLinkState
import dev.youdroid.mobideck.desktop.server.camera.LatestFrame
import dev.youdroid.mobideck.desktop.server.camera.LocalCameraConsumer
import dev.youdroid.mobideck.desktop.server.camera.WebcamApi
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// Phase 5 FOUNDATION owns this file; agents append their own fakes at the end (one section each).

/**
 * A stand-in for the macOS Camera Extension's loopback server on `127.0.0.1` (port of
 * desktop-companion/src/testing/fake-camera-extension.ts). Records what the companion sends (decoded
 * frames) and can push demand messages back. Real TCP on an ephemeral port by default: tests never
 * touch the real 7719 or the Mac's camera. Blocking I/O on daemon threads; [until] suspends.
 */
class FakeCameraExtension : AutoCloseable {
    val frames: MutableList<CameraRelayFrame> = CopyOnWriteArrayList()
    private val sockets: MutableSet<Socket> = Collections.synchronizedSet(LinkedHashSet())
    private val connectionCount = AtomicInteger()
    private var server: ServerSocket? = null

    /** Connections accepted so far. */
    val connections: Int get() = connectionCount.get()

    /** Connections open now. */
    val connected: Int get() = sockets.size

    /** Listens on 127.0.0.1:[port] (0 = ephemeral) and returns the bound port. */
    fun listen(port: Int = 0): Int {
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), port))
        server = socket
        daemon("fake-camera-extension-accept") { acceptLoop(socket) }
        return socket.localPort
    }

    val port: Int get() = server?.localPort ?: error("not listening")

    /** JSON control messages received so far, parsed. */
    fun controls(): List<JsonObject> =
        frames.filter { it.type == CameraRelayFrameType.CONTROL }.map { Json.parseToJsonElement(it.payload.decodeToString()).jsonObject }

    fun jpegs(): List<ByteArray> = frames.filter { it.type == CameraRelayFrameType.JPEG }.map { it.payload }

    /** Sends a DEMAND frame with this JSON (e.g. `{"want":true,"width":1920,…}`) to every connection. */
    fun sendDemand(demand: JsonObject) = sendRaw(CameraRelayFraming.encode(CameraRelayFrameType.DEMAND, demand.toString().encodeToByteArray()))

    fun sendDemand(json: String) = sendRaw(CameraRelayFraming.encode(CameraRelayFrameType.DEMAND, json.encodeToByteArray()))

    fun sendRaw(bytes: ByteArray) {
        for (socket in openSockets()) {
            try {
                socket.getOutputStream().apply { write(bytes); flush() }
            } catch (_: IOException) {
                // The companion went away; its read loop ends on its own.
            }
        }
    }

    // A synchronized set must be copied under its own lock: the read threads remove sockets concurrently.
    private fun openSockets(): List<Socket> = synchronized(sockets) { sockets.toList() }

    fun dropConnections() {
        for (socket in openSockets()) runCatching { socket.close() }
        sockets.clear()
    }

    /** Waits until [predicate] holds (polled every 10 ms), else throws after [timeoutMs]. */
    suspend fun until(timeoutMs: Long = 2_000, predicate: () -> Boolean) {
        try {
            withTimeout(timeoutMs) { while (!predicate()) delay(POLL_MS) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("timed out waiting for the fake camera extension", e)
        }
    }

    override fun close() {
        dropConnections()
        runCatching { server?.close() }
    }

    private fun acceptLoop(listener: ServerSocket) {
        while (!listener.isClosed) {
            val socket = try {
                listener.accept()
            } catch (_: IOException) {
                return
            }
            socket.tcpNoDelay = true
            connectionCount.incrementAndGet()
            sockets += socket
            daemon("fake-camera-extension-read") { readLoop(socket) }
        }
    }

    private fun readLoop(socket: Socket) {
        val decoder = CameraRelayDecoder()
        val buffer = ByteArray(READ_BUFFER)
        try {
            val input = socket.getInputStream()
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                frames += decoder.push(buffer, 0, n)
            }
        } catch (_: IOException) {
        } catch (_: CameraRelayFramingException) {
        } finally {
            sockets -= socket
            runCatching { socket.close() }
        }
    }

    private fun daemon(name: String, body: () -> Unit) = Thread(body, name).apply { isDaemon = true; start() }

    private companion object {
        const val POLL_MS = 10L
        const val READ_BUFFER = 64 * 1024
    }
}

/** An in-memory extension link: tests drive [state] with [connect] / [demand] and read what was sent. */
class FakeCameraExtensionLink(
    /** False: [sendFrame] answers false as a backed-up socket would. */
    @Volatile var accepting: Boolean = true,
) : CameraExtensionLink {
    private val mutableState = MutableStateFlow(ExtensionLinkState())
    override val state: StateFlow<ExtensionLinkState> = mutableState

    /** Every [setSource] while connected, in order (what the extension would receive). */
    val sources: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    val sentFrames: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())

    @Volatile var started = false
        private set

    @Volatile var closed = false
        private set

    @Volatile private var source: String? = null

    /** The extension connected (and its current source is "re-sent"). */
    fun connect() {
        mutableState.update { it.copy(connected = true) }
        sources += source
    }

    /** The extension went away: disconnected, `want: false`. */
    fun disconnect() {
        mutableState.value = ExtensionLinkState()
    }

    /** The extension asked for (or stopped asking for) video. */
    fun demand(demand: CameraDemand) {
        mutableState.update { it.copy(demand = demand) }
    }

    override fun setSource(name: String?) {
        if (name == source) return
        source = name
        if (mutableState.value.connected) sources += name
    }

    override fun sendFrame(jpeg: ByteArray): Boolean {
        if (!mutableState.value.connected || !accepting) return false
        sentFrames += jpeg
        return true
    }

    override fun start() {
        started = true
    }

    override fun close() {
        closed = true
        mutableState.value = ExtensionLinkState()
    }
}

/** A frame feed driven by the test: [emit] a JPEG; [consumers] counts registered local consumers by kind. */
open class FakeCameraFeed(private val now: () -> Long = { 0L }) : CameraFeed {
    private val listeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()
    private val counts = LocalCameraConsumer.entries.associateWith { AtomicInteger() }

    @Volatile var latest: LatestFrame? = null

    fun consumers(kind: LocalCameraConsumer): Int = counts.getValue(kind).get()

    /** A frame arrives from the phone: kept as the latest and handed to every subscriber. */
    fun emit(jpeg: ByteArray) {
        latest = LatestFrame(jpeg, now())
        listeners.forEach { it(jpeg) }
    }

    /** The phone stopped streaming. */
    fun stop() {
        latest = null
    }

    override fun subscribeFrames(listener: (ByteArray) -> Unit): CameraRelease {
        listeners += listener
        return CameraRelease { listeners -= listener }
    }

    override fun latestFrame(): LatestFrame? = latest

    override fun addLocalConsumer(kind: LocalCameraConsumer): CameraRelease {
        counts.getValue(kind).incrementAndGet()
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        return CameraRelease { if (released.compareAndSet(false, true)) counts.getValue(kind).decrementAndGet() }
    }
}

/** The window's camera API for view-model tests and screenshots: set [status]; [windowOpen] records the window. */
class FakeWebcamApi(status: CameraStatus? = CameraStatus()) : FakeCameraFeed(), WebcamApi {
    override val status = MutableStateFlow(status)

    /** Every [setWindowOpen] call, in order. */
    val windowCalls: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

    val windowOpen: Boolean get() = windowCalls.lastOrNull() == true

    override fun setWindowOpen(open: Boolean) {
        windowCalls += open
        this.status.update { it?.copy(windowOpen = open) }
    }
}
