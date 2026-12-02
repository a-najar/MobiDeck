package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.session.NotReadySessionHandler
import dev.youdroid.mobideck.desktop.server.session.SessionHandler
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.net.BindException
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DeckServerTest {
    private val home = Files.createTempDirectory("mobideck-test")
    private val client = HttpClient(OkHttp) { install(WebSockets) }
    private val servers = mutableListOf<DeckServer>()

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun server(handler: SessionHandler, port: Int = freePort()) =
        DeckServer(ServerConfig(port = port, home = home, host = "127.0.0.1"), handler).also { servers += it }

    @AfterTest
    fun tearDown() = runBlocking {
        servers.forEach { it.stop() }
        client.close()
    }

    @Test
    fun `the placeholder session refuses with try-again-later`() = runBlocking {
        val server = server(NotReadySessionHandler).apply { start() }
        val reason = withTimeout(TIMEOUT_MS) {
            var closed: CloseReason? = null
            client.webSocket(host = "127.0.0.1", port = server.boundPort!!, path = "/") {
                for (frame in incoming) Unit // drain until the server closes
                closed = closeReason.await()
            }
            closed
        }
        assertEquals(CloseReason.Codes.TRY_AGAIN_LATER.code, assertNotNull(reason).code)
    }

    @Test
    fun `connections on path slash reach the session handler`() = runBlocking {
        val hello = """{"type":"error","code":"NOT_AUTHENTICATED","message":"hi"}"""
        val server = server({ socket -> socket.send(Frame.Text(hello)) }).apply { start() }
        val text = withTimeout(TIMEOUT_MS) {
            var received: String? = null
            client.webSocket(host = "127.0.0.1", port = server.boundPort!!, path = "/") {
                received = (incoming.receive() as Frame.Text).readText()
            }
            received
        }
        assertEquals(hello, text)
    }

    @Test
    fun `a taken port fails start with BindException`() = runBlocking {
        val first = server(NotReadySessionHandler).apply { start() }
        val second = server(NotReadySessionHandler, port = first.boundPort!!)
        assertFailsWith<BindException> { second.start() }
        Unit
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
