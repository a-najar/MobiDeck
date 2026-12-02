package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PointerButton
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
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** v1.4 T5: pointer/scroll coalescing (≤ 60/s, deltas summed) over a real socket. */
open class WebSocketDeckRemoteMotionTest {

    /** `WebSocketDeckRemoteMotionKtorTest` overrides this to run every case on the common Ktor client. */
    protected open val transportKind: TestTransport get() = TestTransport.OkHttp
    private val transport by lazy { transportKind.open() }

    private val server = MockWebServer()
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = InMemoryPairingStore()
    private val received = CopyOnWriteArrayList<String>()
    private lateinit var remote: WebSocketDeckRemote
    private lateinit var desktop: DesktopEndpoint
    private var peer: WebSocket? = null

    @Before
    fun setUp() {
        server.start()
        desktop = DesktopEndpoint(server.hostName, server.port, "Test Mac")
        store.saveToken(desktop, "srv-1", "tok")
        remote = WebSocketDeckRemote(transport.sockets, store, "JUnit", scope, InMemoryKeyImageCache(), dispatcher, listOf(10L))
        server.enqueue(companion())
    }

    @After
    fun tearDown() {
        // Close both ends first so MockWebServer.close() doesn't wait on a live socket.
        runBlocking(dispatcher) { remote.disconnect() }
        peer?.close(1000, null)
        scope.cancel()
        dispatcher.close()
        server.close()
        transport.close()
    }

    @Test
    fun `a burst of moves is coalesced and no motion is lost`() = runBlocking {
        connect()
        repeat(200) { remote.movePointer(1f, -0.5f) }
        // The first move goes at once; the rest arrive summed in one deferred flush.
        withTimeout(TIMEOUT_MS) { while (sum("pointer", "dx") < 200f) delay(10) }
        delay(100)
        val pointers = messages("pointer")
        assertTrue("sent ${pointers.size} messages for a burst", pointers.size <= 3)
        assertEquals(200f, sum("pointer", "dx"), 0.01f)
        assertEquals(-100f, sum("pointer", "dy"), 0.01f)
    }

    @Test
    fun `a click flushes pending motion first, so it lands where the pointer went`() = runBlocking {
        connect()
        remote.movePointer(5f, 0f)
        remote.movePointer(7f, 0f) // pending: within the interval
        remote.scroll(0f, 3f)      // pending too
        remote.click(PointerButton.Left, ClickState.Click)
        withTimeout(TIMEOUT_MS) { while (received.size < 5) delay(10) }
        assertEquals(
            listOf(
                """{"type":"pointer","dx":5.0,"dy":0.0}""",
                """{"type":"pointer","dx":7.0,"dy":0.0}""",
                """{"type":"scroll","dx":0.0,"dy":3.0}""",
                """{"type":"click","button":"left","state":"click"}""",
            ),
            received.drop(1),
        )
        delay(100)
        assertEquals("the deferred flush has nothing left to send", 5, received.size)
    }

    @Test
    fun `disconnecting drops pending motion`() = runBlocking {
        connect()
        remote.movePointer(5f, 0f)
        remote.movePointer(9f, 0f)
        remote.disconnect()
        delay(150)
        assertEquals(listOf("""{"type":"pointer","dx":5.0,"dy":0.0}"""), received.drop(1))
    }

    @Test
    fun `a keyboard burst over the desktop's 30 per second is paced, in order, and nothing is dropped`() = runBlocking {
        connect()
        // What an autocorrect / delete-word edit does: 32 Backspaces, then the replacement text.
        repeat(32) { remote.typeKey("backspace", emptySet()) }
        remote.typeText("the ")
        remote.typeText("end")
        delay(150)
        val firstSecond = received.drop(1).size
        assertTrue("sent $firstSecond input messages at once", firstSecond <= 25)
        withTimeout(TIMEOUT_MS) { while (messages("typeText").isEmpty()) delay(20) }
        delay(100)
        val input = received.drop(1)
        assertEquals(List(32) { """{"type":"typeKey","key":"backspace","modifiers":[]}""" }, input.take(32))
        assertEquals(listOf("""{"type":"typeText","text":"the end"}"""), input.drop(32))
    }

    @Test
    fun `disconnecting drops paced input that hasn't gone out yet`() = runBlocking {
        connect()
        repeat(30) { remote.typeKey("a", emptySet()) }
        remote.disconnect()
        delay(1_200)
        assertEquals(25, received.drop(1).size)
    }

    private fun messages(type: String) = received.map { Json.parseToJsonElement(it).jsonObject }
        .filter { it["type"]?.jsonPrimitive?.content == type }

    private fun sum(type: String, field: String): Float = messages(type).sumOf { it[field]!!.jsonPrimitive.float.toDouble() }.toFloat()

    private suspend fun connect() {
        remote.connect(desktop)
        withTimeout(TIMEOUT_MS) { remote.state.first { it is ConnectionState.Connected } }
        withTimeout(TIMEOUT_MS) { while (peer == null) delay(10) }
        withTimeout(TIMEOUT_MS) { remote.serverFeatures.first { "pointer" in it } }
    }

    private fun companion(): MockResponse =
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            // Acknowledge the phone's close as the real companion does, so MockWebServer can shut down.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                received += text
                val type = Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content
                if (type == "hello") {
                    webSocket.send("""{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake","features":["pointer","keyboard"]}""")
                    webSocket.send(LAYOUT)
                    peer = webSocket
                }
            }
        }).build()

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val LAYOUT = """{"type":"layout","profile":{"name":"P","columns":1,"rows":1,"pages":[{"id":"main","name":"Main","keys":[]}]}}"""
    }
}
