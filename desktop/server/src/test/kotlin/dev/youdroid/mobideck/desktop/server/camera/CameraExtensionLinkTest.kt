package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtension
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * relay-client.test.ts ported: the companion → Camera Extension link against a [FakeCameraExtension]
 * on an ephemeral 127.0.0.1 port. Reconnect timing runs on a manual clock. Never touches 7719 or the
 * Mac's camera.
 */
class CameraExtensionLinkTest {
    private val links = mutableListOf<SocketCameraExtensionLink>()
    private val extensions = mutableListOf<FakeCameraExtension>()
    private val logger = RecordingLogger()

    @AfterTest
    fun tearDown() {
        links.forEach { it.close() }
        extensions.forEach { it.close() }
    }

    private fun extension(port: Int = 0): Pair<FakeCameraExtension, Int> {
        val ext = FakeCameraExtension()
        extensions += ext
        return ext to ext.listen(port)
    }

    private class Harness(val link: SocketCameraExtensionLink, val attempts: List<Int>, val timer: ManualTimer)

    private fun link(port: Int, timer: ManualTimer = ManualTimer()): Harness {
        val attempts = Collections.synchronizedList(mutableListOf<Int>())
        val link = SocketCameraExtensionLink(
            port = port,
            logger = logger,
            timer = timer,
            connect = { host, p ->
                assertEquals("127.0.0.1", host) // loopback only, never anything else
                attempts += p
                SocketCameraExtensionLink.connectLoopback(host, p)
            },
        )
        links += link
        return Harness(link, attempts, timer)
    }

    private suspend fun SocketCameraExtensionLink.awaitState(predicate: (ExtensionLinkState) -> Boolean): ExtensionLinkState =
        withTimeout(TIMEOUT_MS) { state.first(predicate) }

    private suspend fun ManualTimer.awaitPending(vararg expected: Long) {
        withTimeout(TIMEOUT_MS) { while (pendingDelays().isEmpty()) delay(POLL_MS) }
        assertEquals(expected.toList(), pendingDelays())
    }

    @Test
    fun `defaults to port 7719 and lets MOBIDECK_CAMERA_PORT override it`() {
        assertEquals(7719, CameraPorts.fromEnv { null }.extension)
        assertEquals(7741, CameraPorts.fromEnv { if (it == "MOBIDECK_CAMERA_PORT") "7741" else null }.extension)
        assertEquals(7719, CameraPorts.fromEnv { if (it == "MOBIDECK_CAMERA_PORT") "nope" else null }.extension)
    }

    @Test
    fun `backs off 1 s, 2 s, 4 s, 8 s, then 10 s forever`() {
        assertEquals(
            listOf(1000L, 2000L, 4000L, 8000L, 10000L, 10000L, 10000L, 10000L),
            listOf(0, 1, 2, 3, 4, 5, 30, Int.MAX_VALUE).map { SocketCameraExtensionLink.reconnectDelayMs(it) },
        )
    }

    @Test
    fun `sends the hello first, then the source, reports demand, forwards frames byte for byte`() = runBlocking {
        val (ext, port) = extension()
        val link = link(port).link
        link.start()
        link.start() // idempotent
        assertEquals(ExtensionLinkState(connected = true, demand = CameraDemand.NONE), link.awaitState { it.connected })
        ext.until { ext.controls().size >= 2 }
        assertEquals(listOf("""{"hello":"mobideck","v":1}""", """{"source":null}"""), ext.controls().map { it.toString() })
        assertEquals(1, ext.connections)

        ext.sendDemand("""{"want":true,"width":1920,"height":1080,"fps":30}""")
        assertEquals(CameraDemand(true, 1920, 1080, 30), link.awaitState { it.demand.want }.demand)

        link.setSource("Pixel 9")
        link.setSource("Pixel 9") // unchanged: not re-sent
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(300_000) { 7 } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        assertTrue(link.sendFrame(jpeg))
        ext.until { ext.jpegs().size == 1 }
        assertContentEquals(jpeg, ext.jpegs().single())
        link.setSource(null)
        ext.until { ext.controls().size == 4 }
        assertEquals(listOf("""{"source":"Pixel 9"}""", """{"source":null}"""), ext.controls().drop(2).map { it.toString() })
        assertTrue(logger.infos.any { it.contains("connected to the MobiDeck camera extension (127.0.0.1:$port)") }, logger.infos.toString())
    }

    @Test
    fun `a frame's header and bytes are never split by a control message`() = runBlocking {
        val (ext, port) = extension()
        val link = link(port).link
        link.start()
        link.awaitState { it.connected }
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(100_000) { 3 }
        repeat(20) { i ->
            assertTrue(link.sendFrame(jpeg))
            link.setSource("phone $i")
        }
        ext.until { ext.jpegs().size == 20 && ext.controls().size == 22 }
        ext.jpegs().forEach { assertContentEquals(jpeg, it) }
        assertEquals("""{"source":"phone 19"}""", ext.controls().last().toString())
    }

    @Test
    fun `drops frames instead of queueing more than about 2 MiB when the extension does not read`() = runBlocking {
        // A server that accepts and never reads: the kernel buffers fill, then the link's queue.
        ServerSocket().use { server ->
            server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
            val accepted = Collections.synchronizedList(mutableListOf<Socket>())
            val acceptor = Thread { runCatching { while (true) accepted += server.accept() } }.apply { isDaemon = true; start() }
            val link = link(server.localPort).link
            link.start()
            link.awaitState { it.connected }
            val frame = ByteArray(1024 * 1024) { 1 }
            var sent = 0
            var dropped = 0
            repeat(64) { if (link.sendFrame(frame)) sent++ else dropped++ }
            assertTrue(dropped > 0, "some frames must be dropped")
            assertTrue(sent <= 3, "at most ~2 MiB is queued (sent $sent)")
            link.close()
            accepted.forEach { it.close() }
            acceptor.interrupt()
        }
    }

    @Test
    fun `reconnects with back-off while the extension is away, resets the demand, and re-sends the source`() = runBlocking {
        val port = freePort()
        val harness = link(port)
        val link = harness.link
        val timer = harness.timer
        link.setSource("Pixel 9")
        link.start()
        // Each refused attempt schedules the next one with a longer delay (manual clock).
        for (ms in listOf(1000L, 2000L, 4000L, 8000L, 10000L, 10000L)) {
            timer.awaitPending(ms)
            timer.advance(ms)
        }
        timer.awaitPending(10000)
        assertEquals(7, harness.attempts.size)
        assertFalse(link.state.value.connected)

        // The extension comes up: the next attempt connects and the back-off resets.
        val (ext, _) = extension(port)
        timer.advance(10000)
        link.awaitState { it.connected }
        ext.until { ext.controls().size >= 2 }
        assertEquals(listOf("""{"hello":"mobideck","v":1}""", """{"source":"Pixel 9"}"""), ext.controls().map { it.toString() })

        ext.sendDemand("""{"want":true}""")
        link.awaitState { it.demand.want }
        ext.dropConnections()
        // Nobody can be using a camera we aren't connected to.
        assertEquals(ExtensionLinkState(), link.awaitState { !it.connected })
        timer.awaitPending(1000)
        assertTrue(logger.infos.any { it.contains("disconnected; retrying in the background") }, logger.infos.toString())
        assertFalse(link.sendFrame(byteArrayOf(0xFF.toByte(), 0xD8.toByte())), "not connected: dropped")
    }

    @Test
    fun `closes the connection when the extension announces an oversized payload`() = runBlocking {
        val (ext, port) = extension()
        val harness = link(port)
        val link = harness.link
        link.start()
        link.awaitState { it.connected }
        ext.until { ext.controls().size >= 2 } // the extension has accepted the connection
        ext.sendRaw(byteArrayOf(CameraRelayFrameType.DEMAND.toByte(), 0x00, 0x20, 0x00, 0x01)) // 2 MiB + 1, no payload yet
        link.awaitState { !it.connected }
        harness.timer.awaitPending(1000)
        assertTrue(logger.warns.any { it.contains("closing the extension connection") }, logger.warns.toString())
    }

    @Test
    fun `ignores unknown frame types and malformed demand`() = runBlocking {
        val (ext, port) = extension()
        val link = link(port).link
        link.start()
        link.awaitState { it.connected }
        ext.until { ext.controls().size >= 2 }
        ext.sendRaw(CameraRelayFraming.encode(0x55, "?".encodeToByteArray()))
        ext.sendRaw(CameraRelayFraming.encode(CameraRelayFrameType.DEMAND, """{"width":1}""".encodeToByteArray()))
        ext.sendDemand("""{"want":true,"fps":15}""")
        assertEquals(CameraDemand(true, 1280, 720, 15), link.awaitState { it.demand.want }.demand)
        assertTrue(link.state.value.connected)
        assertEquals(1, logger.warns.count { it.contains("malformed demand") }, logger.warns.toString())
    }

    @Test
    fun `close() stops reconnecting and never sends frames afterwards`() = runBlocking {
        val port = freePort()
        val harness = link(port)
        harness.link.start()
        harness.timer.awaitPending(1000)
        harness.link.close()
        assertEquals(emptyList(), harness.timer.pendingDelays())
        harness.timer.advance(60_000)
        delay(50)
        assertEquals(1, harness.attempts.size)
        assertFalse(harness.link.sendFrame(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
    }

    @Test
    fun `close() while connected disconnects, resets the state and the extension sees the connection end`() = runBlocking {
        val (ext, port) = extension()
        val harness = link(port)
        val link = harness.link
        link.start()
        link.awaitState { it.connected }
        // The link is connected once the kernel accepts; the fake only sends to sockets its accept
        // thread has registered, so a demand sent before that is lost (raced on Windows CI).
        ext.until { ext.controls().size >= 2 }
        ext.sendDemand("""{"want":true}""")
        link.awaitState { it.demand.want }
        link.close()
        link.close() // idempotent
        assertEquals(ExtensionLinkState(), link.state.value)
        ext.until { ext.connected == 0 }
        delay(50)
        assertEquals(emptyList(), harness.timer.pendingDelays())
        assertEquals(1, ext.connections)
        assertTrue(logger.infos.any { it.contains("closed the camera extension connection") }, logger.infos.toString())
    }

    @Test
    fun `the default timer reconnects on real time`() = runBlocking {
        val port = freePort()
        val link = SocketCameraExtensionLink(port, ServerLogger.SILENT, minReconnectMs = 20, maxReconnectMs = 40)
        links += link
        link.start()
        delay(100) // a few refused attempts
        val (ext, _) = extension(port)
        link.awaitState { it.connected }
        ext.until { ext.controls().size >= 2 }
    }

    /** A port nothing listens on (bound once, then released). */
    private fun freePort(): Int = ServerSocket().use {
        it.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        it.localPort
    }

    /** relay-client.test.ts `FakeTimers`: delays wait until the test advances the clock. */
    class ManualTimer : ReconnectTimer {
        private class Pending(val at: Long, val delayMs: Long, val action: () -> Unit)

        private val pending = mutableListOf<Pending>()
        private var now = 0L

        override fun schedule(delayMs: Long, action: () -> Unit): CameraRelease = synchronized(this) {
            val entry = Pending(now + delayMs, delayMs, action)
            pending += entry
            CameraRelease { synchronized(this) { pending -= entry } }
        }

        fun pendingDelays(): List<Long> = synchronized(this) { pending.map { it.delayMs } }

        fun advance(ms: Long) {
            val due = synchronized(this) {
                now += ms
                pending.filter { it.at <= now }.also { pending -= it.toSet() }
            }
            due.forEach { it.action() }
        }
    }

    private class RecordingLogger : ServerLogger {
        val infos: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val warns: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun info(message: String) {
            infos += message
        }

        override fun warn(message: String) {
            warns += message
        }

        override fun error(message: String) {
            warns += message
        }
    }

    private companion object {
        const val TIMEOUT_MS = 3_000L
        const val POLL_MS = 5L
    }
}
