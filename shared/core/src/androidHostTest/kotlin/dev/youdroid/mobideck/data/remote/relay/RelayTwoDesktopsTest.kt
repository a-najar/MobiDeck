package dev.youdroid.mobideck.data.remote.relay

import dev.youdroid.mobideck.data.remote.WebSocketDeckRemote
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.TransferPhase
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.data.remote.TestTransport
import dev.youdroid.mobideck.testing.InMemoryKeyImageCache
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Two scripted desktops on real sockets, the phone in the middle: one offers a file and streams
 * chunks, the other receives exactly those bytes, in order. No real network beyond localhost.
 */
open class RelayTwoDesktopsTest {

    /** `RelayTwoDesktopsKtorTest` overrides this to run every case on the common Ktor client. */
    protected open val transportKind: TestTransport get() = TestTransport.OkHttp
    private val transport by lazy { transportKind.open() }

    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = InMemoryPairingStore()
    private val sender = FakeDesktop("srv-a", "Mac A")
    private val receiver = FakeDesktop("srv-b", "PC B")
    private lateinit var connections: ComputerConnections
    private lateinit var hub: RelayHub
    private val transferId = "6b1f3a52-8d2e-4c1a-9f0b-1c2d3e4f5a6b"

    @Before
    fun setUp() {
        listOf(sender, receiver).forEach { desktop ->
            desktop.server.start()
            desktop.server.enqueue(desktop.response())
            store.saveToken(desktop.endpoint, desktop.serverId, "tok-${desktop.serverId}")
        }
        connections = ComputerConnections(
            newRemote = { WebSocketDeckRemote(transport.sockets, store, "JUnit", scope, InMemoryKeyImageCache(), dispatcher, listOf(10L)) },
            store = store,
        )
        hub = RelayHub(connections, scope, nowMs = { System.nanoTime() / 1_000_000 }, resumeWindowMs = 60_000L)
    }

    @After
    fun tearDown() {
        scope.cancel()
        dispatcher.close()
        sender.server.close()
        receiver.server.close()
        transport.close()
    }

    @Test
    fun `an offer and its chunks reach the other desktop unchanged and in order`() = runBlocking {
        withContext(dispatcher) {
            connections.connect(sender.endpoint)
            connections.connect(receiver.endpoint)
        }
        withTimeout(TIMEOUT_MS) {
            connections.sessions.value.forEach { session -> session.remote.state.first { it is ConnectionState.Connected } }
        }
        // Each learns about the other through `peers`.
        await { sender.texts.any { it.contains("\"peers\"") && it.contains("srv-b") } }
        await { receiver.texts.any { it.contains("\"peers\"") && it.contains("srv-a") } }
        assertTrue(sender.texts.first().contains("\"relay\"")) // the phone advertises relay in hello

        sender.send("""{"type":"xferOffer","id":"$transferId","to":"srv-b","purpose":"files","files":[{"path":"a.bin","size":30}],"total":30}""")
        await { receiver.texts.any { it.contains("xferOffer") } }
        val forwarded = Json.parseToJsonElement(receiver.texts.first { it.contains("xferOffer") }).jsonObject
        assertEquals("srv-a", forwarded["from"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(null, forwarded["to"])

        receiver.send("""{"type":"xferAccept","id":"$transferId","resume":[{"index":0,"offset":0}]}""")
        await { sender.texts.any { it.contains("xferAccept") } }
        await { hub.transfers.value.firstOrNull()?.phase == TransferPhase.Sending }

        val chunks = (0 until 3).map { chunk(offset = it * 10L, fill = it) }
        chunks.forEach(sender::sendBinary)
        sender.send("""{"type":"xferEnd","id":"$transferId","sha256":["00"]}""")
        await { receiver.texts.any { it.contains("xferEnd") } }

        assertEquals(chunks, receiver.binaries.toList())
        receiver.send("""{"type":"xferDone","id":"$transferId","ok":true,"saved":"a.bin"}""")
        await { sender.texts.any { it.contains("xferDone") } }
        await { hub.transfers.value.firstOrNull()?.phase == TransferPhase.Done }
        assertTrue(sender.binaries.isEmpty()) // nothing echoed back
        await { hub.queuedBytes() == 0L } // everything forwarded has gone out to the network
    }

    private fun chunk(offset: Long, fill: Int): ByteString {
        val id = UUID.fromString(transferId)
        val buffer = ByteBuffer.allocate(RelayWire.HEADER_BYTES + 10)
        buffer.put("MDX1".toByteArray()).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
        buffer.putInt(0).putLong(offset)
        repeat(10) { buffer.put((fill * 16 + it).toByte()) }
        return buffer.array().toByteString()
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(TIMEOUT_MS) {
        while (!condition()) delay(10)
    }

    /** A companion that welcomes with `relay`, sends a layout, and records everything it gets. */
    private class FakeDesktop(val serverId: String, val name: String) {
        val server = MockWebServer()
        val texts = CopyOnWriteArrayList<String>()
        val binaries = CopyOnWriteArrayList<ByteString>()
        @Volatile private var socket: WebSocket? = null

        val endpoint: DesktopEndpoint get() = DesktopEndpoint(server.hostName, server.port, name, serverId = serverId)

        fun send(text: String) = checkNotNull(socket).send(text)

        fun sendBinary(bytes: ByteString) = checkNotNull(socket).send(bytes)

        fun response(): MockResponse = MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            // Acknowledge the phone's close as the real companion does, so MockWebServer can shut down.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                texts += text
                if (Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content == "hello") {
                    socket = webSocket
                    webSocket.send("""{"type":"welcome","v":1,"serverId":"$serverId","serverName":"$name","features":["relay"]}""")
                    webSocket.send(LAYOUT)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                binaries += bytes
            }
        }).build()
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val LAYOUT = """{"type":"layout","profile":{"name":"P","columns":1,"rows":1,"pages":[{"id":"main","name":"Main","keys":[]}]}}"""
    }
}
