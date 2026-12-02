package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckProfileSummary
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyModifier
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.PointerButton
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.ShowPageHint
import dev.youdroid.mobideck.testing.InMemoryKeyImageCache
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** v1.4 over real sockets against a scripted companion (see WebSocketDeckRemoteTest for v1–v1.3). */
open class WebSocketDeckRemoteV14Test {

    /** `WebSocketDeckRemoteV14KtorTest` overrides this to run every case on the common Ktor client. */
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
        store.saveToken(desktop, "srv-1", TOKEN)
        remote = WebSocketDeckRemote(transport.sockets, store, "JUnit", scope, InMemoryKeyImageCache(), dispatcher, listOf(10L))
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
    fun `hello lists the client features and welcome features gate v1_4 messages`() = runBlocking {
        server.enqueue(companion(features = """["gestures","profiles","pointer","keyboard"]"""))
        connect()
        assertEquals(setOf("gestures", "profiles", "pointer", "keyboard"), remote.serverFeatures.value)
        val hello = received.first { it.contains("\"hello\"") }
        assertTrue(hello, hello.contains("\"features\":[\"keyState\""))

        remote.selectProfile("code")
        remote.movePointer(5f, -2000f)
        remote.scroll(0f, 3f)
        remote.click(PointerButton.Right, ClickState.Down)
        remote.typeText("hi")
        remote.typeText("bad\u0007") // dropped locally
        remote.typeKey("a", setOf(KeyModifier.Shift, KeyModifier.Cmd))
        remote.typeKey("hyper") // dropped locally
        awaitReceived(6)
        assertEquals(
            listOf(
                """{"type":"selectProfile","id":"code"}""",
                """{"type":"pointer","dx":5.0,"dy":-1000.0}""",
                """{"type":"scroll","dx":0.0,"dy":3.0}""",
                """{"type":"click","button":"right","state":"down"}""",
                """{"type":"typeText","text":"hi"}""",
                """{"type":"typeKey","key":"a","modifiers":["cmd","shift"]}""",
            ),
            received.drop(1),
        )
    }

    @Test
    fun `without advertised features nothing v1_4 is sent and gestures fail locally`() = runBlocking {
        server.enqueue(companion(features = null))
        connect()
        assertTrue(remote.serverFeatures.value.isEmpty())
        remote.selectProfile("code")
        remote.movePointer(1f, 1f)
        remote.typeText("hi")
        val result = async(start = CoroutineStart.UNDISPATCHED) { remote.pressResults.first() }
        remote.press("k", KeyGesture.Hold)
        assertEquals(PressResult("k", ok = false, message = null), withTimeout(TIMEOUT_MS) { result.await() })
        delay(200)
        assertEquals(1, received.size) // just the hello
    }

    @Test
    fun `a hold press carries the gesture when advertised, a tap leaves it out`() = runBlocking {
        server.enqueue(companion(features = """["gestures"]"""))
        connect()
        remote.press("k", KeyGesture.Hold)
        remote.press("k")
        awaitReceived(2)
        assertTrue(received[1], received[1].contains("\"gesture\":\"hold\""))
        assertTrue(received[2], !received[2].contains("gesture"))
    }

    @Test
    fun `keyState, profiles, features and showPage flow to the port and a new layout clears overrides`() = runBlocking {
        server.enqueue(companion(features = """["gestures"]"""))
        connect()
        val hint = async(start = CoroutineStart.UNDISPATCHED) { remote.showPageHints.first() }
        peer!!.send("""{"type":"keyState","keys":[{"id":"mute","on":true},{"id":"cpu","caption":"9%"}]}""")
        peer!!.send("""{"type":"keyState","keys":[{"id":"cpu"}]}""")
        peer!!.send("""{"type":"profiles","active":"default","profiles":[{"id":"default","name":"Default"}]}""")
        peer!!.send("""{"type":"features","features":["gestures","pointer"]}""")
        peer!!.send("""{"type":"showPage","pageId":"main","reason":"app","app":"Safari"}""")
        assertEquals(ShowPageHint("main", "Safari"), withTimeout(TIMEOUT_MS) { hint.await() })
        assertEquals(mapOf("mute" to KeyStateOverride("mute", on = true)), remote.keyStates.value)
        assertEquals(DeckProfiles("default", listOf(DeckProfileSummary("default", "Default"))), remote.profiles.value)
        assertEquals(setOf("gestures", "pointer"), remote.serverFeatures.value)

        peer!!.send(LAYOUT)
        withTimeout(TIMEOUT_MS) { remote.keyStates.first { it.isEmpty() } }

        remote.disconnect()
        assertTrue(remote.serverFeatures.value.isEmpty())
        assertNull(remote.profiles.value)
    }

    private suspend fun connect() {
        remote.connect(desktop)
        withTimeout(TIMEOUT_MS) { remote.state.first { it is ConnectionState.Connected } }
        withTimeout(TIMEOUT_MS) { while (peer == null) delay(10) }
    }

    private suspend fun awaitReceived(extra: Int) {
        withTimeout(TIMEOUT_MS) { while (received.size < 1 + extra) delay(10) }
    }

    private fun companion(features: String?): MockResponse =
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            // Acknowledge the phone's close as the real companion does, so MockWebServer can shut down.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                received += text
                val type = Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content
                if (type == "hello") {
                    val featuresJson = features?.let { ""","features":$it""" } ?: ""
                    webSocket.send("""{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake"$featuresJson}""")
                    webSocket.send(LAYOUT)
                    peer = webSocket
                }
            }
        }).build()

    private companion object {
        const val TOKEN = "tok-abc"
        const val TIMEOUT_MS = 5_000L
        const val LAYOUT = """{"type":"layout","profile":{"name":"P","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"mute","slot":0,"label":"Mute","toggle":true},{"id":"cpu","slot":1,"label":"CPU"}]}]}}"""
    }
}
