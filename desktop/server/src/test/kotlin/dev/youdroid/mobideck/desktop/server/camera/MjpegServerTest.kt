package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraFeed
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * mjpeg-server.test.ts ported: the loopback MJPEG stream for OBS over real sockets on an EPHEMERAL
 * 127.0.0.1 port (never 7720), fed by a [FakeCameraFeed]; the "JPEGs" are byte strings starting FF D8.
 * The placeholder tick runs on a manual ticker and a manual clock.
 */
class MjpegServerTest {
    private var t = 10_000L
    private val ticker = ManualTicker()
    private val feed = FakeCameraFeed { t }
    private val logger = RecordingLogger()
    private lateinit var server: MjpegServer
    private val open = CopyOnWriteArrayList<Socket>()

    @BeforeTest
    fun setUp() = runBlocking {
        server = starter().start(feed, 0)
    }

    @AfterTest
    fun tearDown() = runBlocking {
        open.forEach { runCatching { it.close() } }
        server.close()
    }

    private fun starter() = LoopbackMjpegServerStarter({ PLACEHOLDER }, logger, clock = { t }, ticker = ticker)

    // ---- a tiny raw HTTP client (so the Host header and methods are exactly what the test says) ----

    private class Response(val status: Int, val headers: Map<String, String>, val input: InputStream, val socket: Socket) {
        fun body(): String = input.readBytes().decodeToString()
    }

    private fun request(path: String, host: String? = "127.0.0.1:${server.port}", method: String = "GET", extra: List<String> = emptyList()): Response {
        val socket = Socket(InetAddress.getLoopbackAddress(), server.port)
        open += socket
        socket.soTimeout = 3_000
        val hostLine = host?.let { "Host: $it\r\n" }.orEmpty()
        val extraLines = extra.joinToString("") { "$it\r\n" }
        socket.getOutputStream().apply { write("$method $path HTTP/1.1\r\n${hostLine}${extraLines}\r\n".encodeToByteArray()); flush() }
        val input = socket.getInputStream().buffered()
        val head = readHead(input).split("\r\n")
        val status = head.first().split(' ')[1].toInt()
        val headers = head.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        return Response(status, headers, input, socket)
    }

    private fun readHead(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        while (!bytes.toString(Charsets.ISO_8859_1).endsWith("\r\n\r\n")) {
            val b = input.read()
            check(b >= 0) { "closed before the response head ended" }
            bytes.write(b)
        }
        return bytes.toString(Charsets.ISO_8859_1).removeSuffix("\r\n\r\n")
    }

    private fun stream(): PartReader {
        val res = request("/webcam.mjpg")
        assertEquals(200, res.status)
        val type = res.headers.getValue("content-type")
        assertTrue(type.startsWith("multipart/x-mixed-replace; boundary="), type)
        assertEquals("no-store, no-cache, must-revalidate", res.headers["cache-control"])
        return PartReader(res.input, type.substringAfter("boundary="))
    }

    /** Parses multipart/x-mixed-replace parts from a response stream on a daemon thread. */
    private class PartReader(private val input: InputStream, private val boundary: String) {
        val parts: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())

        @Volatile var failure: Throwable? = null

        init {
            Thread {
                try {
                    while (true) parts += readPart()
                } catch (e: Throwable) {
                    failure = e
                }
            }.apply { isDaemon = true; start() }
        }

        private fun readPart(): ByteArray {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) throw java.io.EOFException()
                head.append(b.toChar())
            }
            val lines = head.removeSuffix("\r\n\r\n").split("\r\n")
            check(lines[0] == "--$boundary") { "each part starts with the boundary: $head" }
            check("Content-Type: image/jpeg" in lines) { head.toString() }
            val length = lines.first { it.startsWith("Content-Length: ") }.substringAfter(": ").toInt()
            val jpeg = input.readNBytes(length)
            check(input.read() == '\r'.code && input.read() == '\n'.code) { "each part ends with CRLF" }
            return jpeg
        }

        suspend fun waitFor(count: Int) {
            withTimeout(3_000) { while (parts.size < count) delay(10) }
        }
    }

    private suspend fun until(check: () -> Boolean) = withTimeout(3_000) { while (!check()) delay(10) }

    // ---- the reference cases ----

    @Test
    fun `binds 127_0_0_1 on the given ephemeral port and reports the page URL`() {
        assertNotEquals(7720, server.port)
        assertEquals("http://127.0.0.1:${server.port}/webcam", server.pageUrl)
        assertEquals("http://127.0.0.1:${server.port}/webcam.mjpg", server.streamUrl)
        assertTrue(logger.infos.any { it.contains("local stream for OBS at ${server.pageUrl} (loopback only)") }, logger.infos.toString())
        // Not reachable on another interface: the listener is bound to loopback only.
        val nonLoopback = java.net.NetworkInterface.networkInterfaces().toList()
            .flatMap { it.inetAddresses().toList() }.firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }
        if (nonLoopback != null) {
            assertFailsWith<java.io.IOException> { Socket().use { it.connect(InetSocketAddress(nonLoopback, server.port), 500) } }
        }
    }

    @Test
    fun `streams multipart JPEG parts - the placeholder first, then each phone frame byte for byte`() = runBlocking {
        val reader = stream()
        reader.waitFor(1)
        assertContentEquals(PLACEHOLDER, reader.parts[0], "no phone yet: the placeholder")
        val a = jpeg(5000, 2)
        val b = jpeg(70_000, 3)
        feed.emit(a)
        feed.emit(b)
        reader.waitFor(3)
        assertContentEquals(a, reader.parts[1])
        assertContentEquals(b, reader.parts[2])
    }

    @Test
    fun `a viewer joining mid-stream gets the latest frame right away`() = runBlocking {
        val a = jpeg(3000, 4)
        feed.emit(a)
        val reader = stream()
        reader.waitFor(1)
        assertContentEquals(a, reader.parts[0])
    }

    @Test
    fun `sends the placeholder when no frame arrived for over 1_5 s, and when the phone stops`() = runBlocking {
        val reader = stream()
        reader.waitFor(1) // placeholder (no frame yet)
        val a = jpeg(2000, 5)
        feed.emit(a)
        reader.waitFor(2)
        t += 1000
        ticker.tick() // 1 s old: still fresh, nothing new
        t += 400
        ticker.tick() // 1.4 s
        delay(50)
        assertEquals(2, reader.parts.size)
        t += 200 // 1.6 s without a frame
        ticker.tick()
        reader.waitFor(3)
        assertContentEquals(PLACEHOLDER, reader.parts[2])
        t += 300
        ticker.tick() // the placeholder repeats about once a second, not every tick
        delay(50)
        assertEquals(3, reader.parts.size)
        t += 1000
        ticker.tick()
        reader.waitFor(4)
        feed.emit(a) // video is back
        reader.waitFor(5)
        assertContentEquals(a, reader.parts[4])
        feed.stop()
        t += 1000
        ticker.tick()
        reader.waitFor(6)
        assertContentEquals(PLACEHOLDER, reader.parts[5], "no phone: the placeholder")
        assertEquals(listOf(MjpegHttp.PLACEHOLDER_TICK_MS), ticker.intervals)
    }

    @Test
    fun `a viewer is camera demand - registered on connect, released after it disconnects`() = runBlocking {
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer))
        val reader = stream()
        reader.waitFor(1)
        assertEquals(1, feed.consumers(LocalCameraConsumer.Viewer))
        assertEquals(1, server.viewers())
        open.single().close()
        until { feed.consumers(LocalCameraConsumer.Viewer) == 0 }
        until { server.viewers() == 0 }
        assertEquals(0, feed.consumers(LocalCameraConsumer.Window))
    }

    @Test
    fun `serves at most 4 viewers and answers 503 beyond that`() = runBlocking {
        repeat(4) { stream().waitFor(1) }
        val fifth = request("/webcam.mjpg")
        assertEquals(503, fifth.status)
        assertEquals("5", fifth.headers["retry-after"])
        assertEquals("At most 4 viewers at once.\n", fifth.body())
        assertEquals(4, server.viewers())
        assertEquals(4, feed.consumers(LocalCameraConsumer.Viewer))
        open.first().close() // one leaves: there is room again
        until { server.viewers() == 3 }
        stream().waitFor(1)
        assertEquals(4, server.viewers())
    }

    @Test
    fun `rejects non-loopback Host headers with 403 (DNS rebinding)`() {
        val port = server.port
        for (host in listOf("evil.example", "evil.example:$port", "127.0.0.1.evil.example:$port", "192.168.1.5:$port", "127.0.0.1:${port + 1}", null)) {
            val res = request("/webcam.mjpg", host)
            assertEquals(403, res.status, host.toString())
            assertEquals("Forbidden.\n", res.body())
        }
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer), "a refused request is not demand")
        for (host in listOf("127.0.0.1:$port", "localhost:$port", "localhost")) {
            val res = request("/webcam", host)
            assertEquals(200, res.status, host)
            res.body()
        }
        assertFalse(isLoopbackHost(null, 7720))
        assertTrue(isLoopbackHost("LOCALHOST:7720", 7720))
        assertTrue(isLoopbackHost(" 127.0.0.1 ", 7720))
        assertFalse(isLoopbackHost("[::1]:7720", 7720))
    }

    @Test
    fun `serves the webcam page for OBS - black, the stream letterboxed, a strict CSP`() {
        val res = request("/webcam")
        assertEquals(200, res.status)
        assertTrue(res.headers.getValue("content-type").startsWith("text/html"))
        assertEquals("no-referrer", res.headers["referrer-policy"])
        val csp = res.headers.getValue("content-security-policy")
        assertTrue("default-src 'none'" in csp, csp)
        assertTrue(Regex("img-src http://127\\.0\\.0\\.1:${server.port}(;|$)").containsMatchIn(csp), csp)
        val html = res.body()
        assertTrue("<title>MobiDeck Webcam</title>" in html)
        assertTrue("background:#000" in html)
        assertTrue("object-fit:contain" in html)
        assertTrue("width:100vw;height:100vh" in html)
        assertTrue("<img src=\"http://127.0.0.1:${server.port}/webcam.mjpg\"" in html)
        assertFalse("<script" in html)
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer), "the page itself is not demand (its <img> is)")
        assertEquals(200, request("/webcam/?x=1").status)
    }

    @Test
    fun `the page's style hash matches its inline style`() {
        val page = webcamPageHtml(7720)
        val style = Regex("<style>(.*)</style>").find(page.html)!!.groupValues[1]
        val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(style.encodeToByteArray()))
        assertTrue("style-src 'sha256-$hash'" in page.csp, page.csp)
        assertTrue(page.csp.endsWith("base-uri 'none'; form-action 'none'"), page.csp)
    }

    @Test
    fun `404 for other paths, 405 for other methods, HEAD on the stream adds no viewer`() {
        val missing = request("/")
        assertEquals(404, missing.status)
        assertEquals("Not found.\n", missing.body())
        val post = request("/webcam.mjpg", method = "POST")
        assertEquals(405, post.status)
        assertEquals("GET, HEAD", post.headers["allow"])
        post.body()
        val head = request("/webcam.mjpg", method = "HEAD")
        assertEquals(200, head.status)
        assertEquals("", head.body())
        assertEquals(0, server.viewers())
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer))
    }

    @Test
    fun `drops frames for a viewer that does not read, instead of buffering them`() = runBlocking {
        // A small queue bound (64 KiB) so the assertion is tight: once the kernel buffers are full,
        // at most the queue bound plus one part is ever held for the stalled viewer.
        val small = LoopbackMjpegServerStarter({ PLACEHOLDER }, logger, clock = { t }, ticker = ManualTicker(), maxQueuedBytes = 64L * 1024).start(feed, 0)
        try {
            val socket = Socket(InetAddress.getLoopbackAddress(), small.port)
            open += socket
            socket.receiveBufferSize = 64 * 1024
            socket.getOutputStream().apply { write("GET /webcam.mjpg HTTP/1.1\r\nHost: 127.0.0.1:${small.port}\r\n\r\n".encodeToByteArray()); flush() }
            until { small.viewers() == 1 }
            // Never reads: the kernel buffers fill, then the server's queue would grow.
            val frame = jpeg(512 * 1024, 9)
            val sent = 200 // 100 MiB offered in total
            repeat(sent) { i ->
                feed.emit(frame)
                if (i % 10 == 0) delay(1)
            }
            val dropped = small.droppedFrames()
            // Written + queued: what the kernel took (send + receive buffers, a few MiB at most) and one
            // more part over the 64 KiB bound. A queue that grew 10x too far would blow past this.
            val kept = sent - dropped
            assertTrue(kept * frame.size <= 12L * 1024 * 1024, "bounded ($kept of $sent frames written or queued)")
            assertTrue(dropped >= sent - 24, "all but a handful dropped ($dropped/$sent)")
        } finally {
            small.close()
        }
    }

    // ---- beyond the reference: robustness and the edges ----

    @Test
    fun `a malformed or oversized request head only drops that connection`() = runBlocking {
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.soTimeout = 3_000
            socket.getOutputStream().apply { write("NONSENSE\r\n\r\n".encodeToByteArray()); flush() }
            assertEquals(-1, socket.getInputStream().read())
        }
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.soTimeout = 3_000
            runCatching { socket.getOutputStream().apply { write(ByteArray(MjpegHttp.MAX_REQUEST_HEAD_BYTES + 10) { 'a'.code.toByte() }); flush() } }
            assertEquals(-1, runCatching { socket.getInputStream().read() }.getOrDefault(-1))
        }
        assertEquals(200, request("/webcam").status)
    }

    @Test
    fun `a client that drips its request head is dropped at the total deadline`() = runBlocking {
        val quick = LoopbackMjpegServerStarter({ PLACEHOLDER }, logger, clock = { t }, ticker = ManualTicker(), headTimeoutMs = 600).start(feed, 0)
        try {
            Socket(InetAddress.getLoopbackAddress(), quick.port).use { socket ->
                socket.soTimeout = 5_000
                val out = socket.getOutputStream()
                val started = System.nanoTime()
                // One byte every 100 ms: each read alone is well inside the timeout, the head never ends.
                // Writes start failing once the server has hung up (reset after the first write past it).
                var failedAtMs = -1L
                for (i in 0 until 60) {
                    val ok = runCatching { out.write('G'.code); out.flush() }.isSuccess
                    if (!ok) {
                        failedAtMs = (System.nanoTime() - started) / 1_000_000
                        break
                    }
                    Thread.sleep(100)
                }
                assertTrue(failedAtMs in 500..3_000, "dropped near the 600 ms deadline (writes failed at $failedAtMs ms)")
            }
            // The server still answers others.
            Socket(InetAddress.getLoopbackAddress(), quick.port).use { socket ->
                socket.soTimeout = 3_000
                socket.getOutputStream().apply { write("GET /webcam HTTP/1.1\r\nHost: localhost\r\n\r\n".encodeToByteArray()); flush() }
                assertTrue(readHead(socket.getInputStream().buffered()).startsWith("HTTP/1.1 200"))
            }
        } finally {
            quick.close()
        }
    }

    @Test
    fun `at most 8 connections may wait for their head - more are closed at once`() = runBlocking {
        val idle = (1..MjpegHttp.MAX_PENDING_HEADS).map {
            Socket(InetAddress.getLoopbackAddress(), server.port).also { s -> open += s }
        }
        // Give the accept loop time to take all eight.
        delay(200)
        Socket(InetAddress.getLoopbackAddress(), server.port).use { extra ->
            extra.soTimeout = 3_000
            assertEquals(-1, runCatching { extra.getInputStream().read() }.getOrDefault(-1), "the ninth waiting connection is refused")
        }
        // A waiting connection that sends its head frees its slot; a real request then gets through.
        idle.first().getOutputStream().apply { write("GET /webcam HTTP/1.1\r\nHost: localhost\r\n\r\n".encodeToByteArray()); flush() }
        idle.first().soTimeout = 3_000
        assertTrue(readHead(idle.first().getInputStream().buffered()).startsWith("HTTP/1.1 200"))
        until { runCatching { request("/webcam").status }.getOrNull() == 200 }
        idle.forEach { it.close() }
    }

    @Test
    fun `a web page from another site can't take a viewer slot - 403 on the stream`() {
        val port = server.port
        for (extra in listOf(
            listOf("Sec-Fetch-Site: cross-site"),
            listOf("Sec-Fetch-Site: same-site"),
            listOf("Origin: https://evil.example"),
            listOf("Origin: null"),
            listOf("Origin: http://127.0.0.1:${port + 1}"),
        )) {
            val res = request("/webcam.mjpg", extra = extra)
            assertEquals(403, res.status, extra.toString())
            res.body()
        }
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer), "a refused request is not demand")
        // Our own page (same-origin), an address typed or pasted into OBS (none) and plain clients pass.
        for (extra in listOf(
            listOf("Sec-Fetch-Site: same-origin", "Origin: http://127.0.0.1:$port"),
            listOf("Sec-Fetch-Site: none"),
            listOf("Origin: http://localhost:$port"),
            emptyList(),
        )) {
            val res = request("/webcam.mjpg", extra = extra)
            assertEquals(200, res.status, extra.toString())
            res.socket.close()
        }
        // The page itself may be opened from anywhere (it is the stream that is demand).
        val page = request("/webcam", extra = listOf("Sec-Fetch-Site: cross-site"))
        assertEquals(200, page.status)
        page.body()
        assertTrue(isCrossSiteRequest(mapOf("sec-fetch-site" to "Cross-Site"), port))
        assertFalse(isCrossSiteRequest(emptyMap(), port))
    }

    @Test
    fun `connections racing close are all closed - none survives the server`() = runBlocking {
        repeat(20) {
            val racing = starter().start(feed, 0)
            val port = racing.port
            val clients = CopyOnWriteArrayList<Socket>()
            val connector = Thread {
                repeat(10) {
                    runCatching {
                        Socket(InetAddress.getLoopbackAddress(), port).also { s ->
                            clients += s
                            s.getOutputStream().apply { write("GET /webcam.mjpg HTTP/1.1\r\nHost: localhost\r\n\r\n".encodeToByteArray()); flush() }
                        }
                    }
                }
            }.apply { start() }
            delay(1)
            racing.close()
            connector.join(3_000)
            for (client in clients) {
                client.soTimeout = 3_000
                // Whatever the server got to send (headers, a placeholder part), it then hung up.
                val ended = runCatching {
                    val input = client.getInputStream()
                    val sink = ByteArray(64 * 1024)
                    while (input.read(sink) >= 0) Unit
                }
                assertTrue(ended.isSuccess || ended.exceptionOrNull() !is java.net.SocketTimeoutException, "a connection outlived close()")
                client.close()
            }
            assertEquals(0, racing.viewers())
        }
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer), "no demand left behind")
    }

    @Test
    fun `close releases every viewer, stops the frames and the ticker, frees the port, and is idempotent`() = runBlocking {
        val reader = stream()
        reader.waitFor(1)
        server.close()
        server.close()
        assertEquals(0, server.viewers())
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer))
        assertEquals(0, ticker.active)
        until { reader.failure != null } // the stream ended
        feed.emit(jpeg(100, 1)) // no subscriber left: nothing happens
        // The port is free again: a new server can take it.
        val again = starter().start(feed, server.port)
        assertEquals(server.port, again.port)
        again.close()
        server = starter().start(feed, 0) // for tearDown
    }

    @Test
    fun `a taken port makes start throw (the companion only warns and turns the OBS route off)`() = runBlocking {
        ServerSocket().use { taken ->
            taken.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
            assertFailsWith<BindException> { starter().start(feed, taken.localPort) }
        }
        assertEquals(1, ticker.active, "only the running server's ticker")
    }

    @Test
    fun `the bundled placeholder is the Electron companion's asset, byte for byte`() {
        val bundled = LoopbackMjpegServerStarter.bundledPlaceholder()
        assertTrue(CameraLimits.isJpeg(bundled))
        val fixtures = Paths.get(System.getProperty("mobideck.fixtures") ?: "../../protocol/fixtures")
        val asset = fixtures.parent.parent.resolve("desktop-companion/assets/webcam-placeholder.jpg")
        assertContentEquals(Files.readAllBytes(asset), bundled)
    }

    @Test
    fun `the default ticker sends the placeholder on real time`() = runBlocking {
        val real = LoopbackMjpegServerStarter({ PLACEHOLDER }, ServerLogger.SILENT).start(feed, 0)
        try {
            val socket = Socket(InetAddress.getLoopbackAddress(), real.port)
            open += socket
            socket.getOutputStream().apply { write("GET /webcam.mjpg HTTP/1.1\r\nHost: localhost\r\n\r\n".encodeToByteArray()); flush() }
            val input = socket.getInputStream().buffered()
            readHead(input)
            val reader = PartReader(input, MjpegHttp.BOUNDARY)
            reader.waitFor(2) // the first right away, the next about a second later
            reader.parts.forEach { assertContentEquals(PLACEHOLDER, it) }
        } finally {
            real.close()
        }
    }

    /** Manual interval: the test fires the placeholder tick. */
    private class ManualTicker : MjpegTicker {
        private val actions = CopyOnWriteArrayList<() -> Unit>()
        val intervals: MutableList<Long> = CopyOnWriteArrayList()
        val active: Int get() = actions.size

        override fun every(intervalMs: Long, action: () -> Unit): CameraRelease {
            intervals += intervalMs
            actions += action
            return CameraRelease { actions -= action }
        }

        fun tick() = actions.forEach { it() }
    }

    private class RecordingLogger : ServerLogger {
        val infos: MutableList<String> = CopyOnWriteArrayList()

        override fun info(message: String) {
            infos += message
        }

        override fun warn(message: String) = Unit

        override fun error(message: String) = Unit
    }

    private companion object {
        fun jpeg(size: Int, fill: Int): ByteArray = ByteArray(size) { fill.toByte() }.also {
            it[0] = 0xFF.toByte()
            it[1] = 0xD8.toByte()
        }

        val PLACEHOLDER = jpeg(64, 7)
    }
}
