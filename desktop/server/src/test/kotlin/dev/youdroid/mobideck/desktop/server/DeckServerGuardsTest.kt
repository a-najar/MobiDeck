package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.data.remote.DeckSocketEvent
import dev.youdroid.mobideck.data.remote.KtorDeckSocketFactory
import dev.youdroid.mobideck.data.remote.deckHttpClient
import dev.youdroid.mobideck.desktop.server.session.SessionHandler
import io.ktor.client.engine.okhttp.OkHttp
import java.io.DataInputStream
import java.io.EOFException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** D1 (browser Origin refused on the upgrade) and D5 (ping / pong timeout) on the real Ktor engine. */
class DeckServerGuardsTest {
    private val home = Files.createTempDirectory("mobideck-guards")
    private val servers = mutableListOf<DeckServer>()
    private val sessionsStarted = AtomicInteger()
    private val sessionsEnded = CopyOnWriteArrayList<Long>()

    /** Keeps every connection open until the peer or the engine ends it; records when it ended. */
    private val holdOpen = SessionHandler { socket ->
        sessionsStarted.incrementAndGet()
        try {
            for (frame in socket.incoming) Unit
        } finally {
            sessionsEnded += System.nanoTime()
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun start(pingPeriodMs: Long = DeckServer.PING_PERIOD_MS, pingTimeoutMs: Long = DeckServer.PING_TIMEOUT_MS) = runBlocking {
        DeckServer(ServerConfig(port = freePort(), home = home, host = "127.0.0.1"), holdOpen, pingPeriodMs = pingPeriodMs, pingTimeoutMs = pingTimeoutMs)
            .also { servers += it }
            .apply { start() }
    }

    @AfterTest
    fun tearDown() {
        runBlocking { servers.forEach { it.stop() } }
        home.toFile().deleteRecursively()
    }

    private fun upgradeRequest(port: Int, extraHeaders: String = "") =
        "GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n$extraHeaders\r\n"

    /** Sends a hand-written upgrade request and returns the HTTP status line's code. */
    private fun upgradeStatus(socket: Socket, port: Int, extraHeaders: String = ""): Int {
        socket.soTimeout = TIMEOUT_MS.toInt()
        socket.getOutputStream().apply { write(upgradeRequest(port, extraHeaders).toByteArray()); flush() }
        val input = socket.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b == -1) break
            head.append(b.toChar())
        }
        return head.lineSequence().first().split(' ')[1].toInt()
    }

    @Test
    fun `isAllowedUpgradeOrigin lets in only clients without an Origin`() {
        assertTrue(isAllowedUpgradeOrigin(null))
        assertTrue(isAllowedUpgradeOrigin(""))
        for (origin in listOf("http://localhost:3000", "https://example.com", "null", "file://", "chrome-extension://abc")) {
            assertFalse(isAllowedUpgradeOrigin(origin), origin)
        }
    }

    @Test
    fun `an upgrade carrying a browser Origin is refused with 403 and never reaches the sessions`() {
        val server = start()
        val port = server.boundPort!!
        Socket("127.0.0.1", port).use { assertEquals(403, upgradeStatus(it, port, "Origin: http://evil.example\r\n")) }
        Socket("127.0.0.1", port).use { assertEquals(403, upgradeStatus(it, port, "Origin: null\r\n")) }
        assertEquals(0, sessionsStarted.get())
        Socket("127.0.0.1", port).use { assertEquals(101, upgradeStatus(it, port)) }
        runBlocking { withTimeout(TIMEOUT_MS) { while (sessionsStarted.get() == 0) delay(10) } }
    }

    @Test
    fun `a peer that stops answering pings is closed once the pong is overdue`() {
        val server = start(pingPeriodMs = 100, pingTimeoutMs = 300)
        val port = server.boundPort!!
        val opcodes = mutableListOf<Int>()
        val started = System.nanoTime()
        Socket("127.0.0.1", port).use { socket ->
            assertEquals(101, upgradeStatus(socket, port))
            // Reads frames but never answers a ping, like a phone whose link went half-open.
            val input = DataInputStream(socket.getInputStream())
            try {
                while (true) {
                    val first = input.readUnsignedByte()
                    var length = (input.readUnsignedByte() and 0x7f).toLong()
                    if (length == 126L) length = input.readUnsignedShort().toLong() else if (length == 127L) length = input.readLong()
                    input.skipNBytes(length)
                    opcodes += first and 0x0f
                }
            } catch (_: EOFException) {
                // the server dropped the connection
            }
        }
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(PING, opcodes.firstOrNull(), "the server pinged first: $opcodes")
        assertTrue(waitedMs < TIMEOUT_MS, "closed after $waitedMs ms")
        runBlocking { withTimeout(TIMEOUT_MS) { while (sessionsEnded.isEmpty()) delay(10) } }
    }

    @Test
    fun `the JVM phone client (Ktor on OkHttp, as Android) answers pings and stays connected`() = runBlocking {
        // Android: OkHttp's own WebSocket (OkHttpDeckSocketFactory). iOS: the common
        // KtorDeckSocketFactory (here on the OkHttp engine; Darwin's NSURLSessionWebSocketTask
        // answers pings itself and is checked on a device).
        val server = start(pingPeriodMs = 100, pingTimeoutMs = 300)
        val port = server.boundPort!!

        val okHttp = OkHttpClient()
        val androidOpen = CompletableDeferred<Unit>()
        val androidClosed = CompletableDeferred<Int>()
        val android = okHttp.newWebSocket(
            Request.Builder().url("ws://127.0.0.1:$port/").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    androidOpen.complete(Unit)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    androidClosed.complete(code)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    androidClosed.complete(-1)
                }
            },
        )
        val ktorHttp = deckHttpClient(OkHttp)
        val ios = KtorDeckSocketFactory(ktorHttp).open("ws://127.0.0.1:$port/")
        try {
            withTimeout(TIMEOUT_MS) {
                androidOpen.await()
                assertEquals(DeckSocketEvent.Open, ios.events.receive())
            }
            delay(1_500) // five ping periods, each well past the pong timeout
            assertFalse(androidClosed.isCompleted, "OkHttp client was disconnected")
            assertTrue(ios.events.tryReceive().getOrNull() == null, "Ktor client saw an event")
            assertTrue(android.send("still here"), "OkHttp client can still send")
            assertEquals(2, sessionsStarted.get())
            assertEquals(emptyList(), sessionsEnded.toList())
        } finally {
            android.cancel()
            ios.close(1000, null)
            ktorHttp.close()
            okHttp.dispatcher.executorService.shutdown()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val PING = 0x9
    }
}
