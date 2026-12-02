package dev.youdroid.mobideck.data.remote.relay

import dev.youdroid.mobideck.data.remote.WebSocketDeckRemote
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RelayFrame
import dev.youdroid.mobideck.domain.remote.RelayListener
import dev.youdroid.mobideck.data.remote.TestTransport
import dev.youdroid.mobideck.testing.InMemoryKeyImageCache
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Binary from a desktop reaches the router only as MDX1 from a desktop that advertises `relay`. */
open class RelayGatingTest {

    /** `RelayGatingKtorTest` overrides this to run every case on the common Ktor client. */
    protected open val transportKind: TestTransport get() = TestTransport.OkHttp
    private val transport by lazy { transportKind.open() }

    private val server = MockWebServer()
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = InMemoryPairingStore()
    private val texts = CopyOnWriteArrayList<String>()
    private val frames = CopyOnWriteArrayList<Int>()
    @Volatile private var peer: WebSocket? = null

    @After
    fun tearDown() {
        scope.cancel()
        dispatcher.close()
        server.close()
        transport.close()
    }

    private suspend fun connectedRemote(features: String): WebSocketDeckRemote {
        server.start()
        server.enqueue(companion(features))
        val desktop = DesktopEndpoint(server.hostName, server.port, "Fake", serverId = "srv-1")
        store.saveToken(desktop, "srv-1", "tok")
        val remote = WebSocketDeckRemote(transport.sockets, store, "JUnit", scope, InMemoryKeyImageCache(), dispatcher, listOf(10L))
        remote.relay.setRelayListener(object : RelayListener {
            override fun onRelayText(json: String) {
                texts += json
            }

            override fun onRelayFrame(frame: RelayFrame) {
                frames += frame.size
            }
        })
        remote.connect(desktop)
        withTimeout(TIMEOUT_MS) { remote.state.first { it is ConnectionState.Connected } }
        withTimeout(TIMEOUT_MS) { while (peer == null) delay(10) }
        return remote
    }

    @Test
    fun `with relay, MDX1 frames and relay messages pass and anything else is dropped`() = runBlocking {
        val remote = connectedRemote("""["relay"]""")
        peer!!.send(("JPEG" + "x".repeat(40)).encodeUtf8())
        peer!!.send(("MDX1" + "x".repeat(40)).encodeUtf8())
        peer!!.send("""{"type":"somethingNew"}""")
        peer!!.send("""{"type":"xferCancel","id":"x","reason":"CANCELLED"}""")
        withTimeout(TIMEOUT_MS) { while (frames.isEmpty() || texts.isEmpty()) delay(10) }
        delay(100)
        assertEquals(listOf(44), frames.toList())
        assertEquals(1, texts.size)
        assertTrue(remote.relay.sendRelayText("""{"type":"peers","peers":[]}"""))
    }

    @Test
    fun `without relay nothing reaches the router and nothing can be sent`() = runBlocking {
        val remote = connectedRemote("""["camera"]""")
        peer!!.send(("MDX1" + "x".repeat(40)).encodeUtf8())
        peer!!.send("""{"type":"xferCancel","id":"x","reason":"CANCELLED"}""")
        delay(200)
        assertTrue(frames.isEmpty())
        assertTrue(texts.isEmpty())
        assertFalse(remote.relay.sendRelayText("""{"type":"peers","peers":[]}"""))
    }

    private fun companion(features: String): MockResponse =
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            // Acknowledge the phone's close as the real companion does, so MockWebServer can shut down.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content == "hello") {
                    webSocket.send("""{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake","features":$features}""")
                    webSocket.send("""{"type":"layout","profile":{"name":"P","columns":1,"rows":1,"pages":[]}}""")
                    peer = webSocket
                }
            }
        }).build()

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
