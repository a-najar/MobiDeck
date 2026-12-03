package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.ConnectionFailure
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingProblem
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.StripItem
import dev.youdroid.mobideck.testing.InMemoryKeyImageCache
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Runs the real client over real sockets against a scripted companion, so the handshake,
 * close codes and reconnect loop are exercised end to end (no OkHttp mocks).
 */
@OptIn(ExperimentalCoroutinesApi::class)
open class WebSocketDeckRemoteTest {

    /** `WebSocketDeckRemoteKtorTest` overrides this to run every case on the common Ktor client. */
    protected open val transportKind: TestTransport get() = TestTransport.OkHttp
    private val transport by lazy { transportKind.open() }

    private val server = MockWebServer()
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = InMemoryPairingStore()
    private val imageCache = InMemoryKeyImageCache()
    private val imageRequests = AtomicInteger()
    private val slides = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Float>>()
    private lateinit var remote: WebSocketDeckRemote
    private lateinit var desktop: DesktopEndpoint

    @Before
    fun setUp() {
        server.start()
        desktop = DesktopEndpoint(server.hostName, server.port, "Test Mac")
        remote = WebSocketDeckRemote(
            transport.sockets, store, "JUnit", scope,
            imageCache = imageCache,
            ioDispatcher = dispatcher,
            reconnectDelaysMs = listOf(10L),
        )
    }

    @After
    fun tearDown() {
        // Close both ends first so MockWebServer.close() doesn't wait on a live socket.
        runBlocking(dispatcher) { remote.disconnect() }
        scope.cancel()
        dispatcher.close()
        server.close()
        transport.close()
    }

    @Test
    fun `without a token it asks for pairing instead of dialling`() = runBlocking {
        remote.connect(desktop)
        assertEquals(ConnectionState.NeedsPairing(desktop, null), awaitState<ConnectionState.NeedsPairing>())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `pairing stores the token and shows the layout`() = runBlocking {
        server.enqueue(companion())
        remote.connect(desktop)
        awaitState<ConnectionState.NeedsPairing>()

        remote.pair(GOOD_CODE)
        val connected = awaitState<ConnectionState.Connected>()
        assertEquals("Fake Companion", connected.serverName)
        assertEquals("srv-1", connected.endpoint.serverId)
        assertEquals(listOf("mute"), connected.profile.pages.single().keys.map { it.id })
        assertEquals(ISSUED_TOKEN, store.tokenFor(desktop))
    }

    @Test
    fun `wrong code ends in NeedsPairing with the reason`() = runBlocking {
        server.enqueue(companion())
        remote.connect(desktop)
        awaitState<ConnectionState.NeedsPairing>()

        remote.pair("000000")
        val state = awaitState<ConnectionState.NeedsPairing> { it.problem != null }
        assertEquals(PairingProblem.WrongCode, state.problem)
        assertNull(store.tokenFor(desktop))
    }

    @Test
    fun `a revoked token is forgotten and pairing is requested again`() = runBlocking {
        store.saveToken(desktop, "srv-1", "stale-token")
        server.enqueue(companion())
        remote.connect(desktop)

        val state = awaitState<ConnectionState.NeedsPairing> { it.problem != null }
        assertEquals(PairingProblem.PairingRevoked, state.problem)
        assertNull(store.tokenFor(desktop))
    }

    @Test
    fun `press round-trips to a pressResult`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion())
        remote.connect(desktop)
        awaitState<ConnectionState.Connected>()

        // UNDISPATCHED: subscribe *before* pressing. pressResults has no replay, so a fast reply
        // arriving before a lazily-started collector would be lost (this flaked under load).
        val result = async(start = CoroutineStart.UNDISPATCHED) { remote.pressResults.first() }
        remote.press("mute")
        assertEquals(PressResult("mute", ok = true, message = "Muted"), withTimeout(TIMEOUT_MS) { result.await() })
    }

    @Test
    fun `a dropped link reconnects with the saved token`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion(dropAfterLayout = true))
        server.enqueue(companion())
        remote.connect(desktop)

        awaitState<ConnectionState.Reconnecting>()
        awaitState<ConnectionState.Connected>()
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `an unreachable desktop fails instead of retrying forever`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.close()
        remote.connect(desktop)
        assertEquals(ConnectionFailure.Unreachable, awaitState<ConnectionState.Failed>().failure)
    }

    @Test
    fun `key images are fetched, verified and cached`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion(image = PICTURE))
        remote.connect(desktop)

        val images = withTimeout(TIMEOUT_MS) { remote.keyImages.first { it.isNotEmpty() } }
        assertArrayEquals(PICTURE, images.getValue(sha256Hex(PICTURE)))
        assertEquals(1, imageRequests.get())
        withTimeout(TIMEOUT_MS) { while (imageCache.entries.isEmpty()) delay(10) }
        assertArrayEquals(PICTURE, imageCache.entries[sha256Hex(PICTURE)])
    }

    @Test
    fun `a cached image is used without asking the desktop`() = runBlocking {
        imageCache.put(sha256Hex(PICTURE), PICTURE)
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion(image = PICTURE))
        remote.connect(desktop)

        withTimeout(TIMEOUT_MS) { remote.keyImages.first { it.isNotEmpty() } }
        assertEquals(0, imageRequests.get())
    }

    @Test
    fun `a picture dropped by a deck switch comes back when a later layout uses it again`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion(image = PICTURE, switchDecksOnPress = true))
        remote.connect(desktop)
        withTimeout(TIMEOUT_MS) { remote.keyImages.first { it.isNotEmpty() } }

        // The companion answers the press with a deck without pictures, then one using the same picture
        // (its key relabelled "Muted", so the test knows that layout arrived). keyImages is a StateFlow:
        // the empty value in between may be conflated away, so wait for the second layout instead.
        remote.press("mute")
        awaitState<ConnectionState.Connected> { it.profile.toString().contains("Muted") }
        val images = withTimeout(TIMEOUT_MS) { remote.keyImages.first { it.isNotEmpty() } }
        assertArrayEquals(PICTURE, images.getValue(sha256Hex(PICTURE)))
    }

    @Test
    fun `an image whose bytes do not match its hash is dropped`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion(image = PICTURE, served = "not the picture".toByteArray()))
        remote.connect(desktop)
        awaitState<ConnectionState.Connected>()

        withTimeout(TIMEOUT_MS) { while (imageRequests.get() == 0) delay(10) }
        delay(200) // give a (wrong) publish the chance to happen
        assertTrue(remote.keyImages.value.isEmpty())
        assertTrue(imageCache.entries.isEmpty())
    }

    @Test
    fun `the strip arrives and slides are throttled but always end on the final value`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion(strip = STRIP))
        remote.connect(desktop)
        val strip = withTimeout(TIMEOUT_MS) { remote.strip.first { it != null } }!!
        assertEquals("strip:volume", strip.controls.single().id)

        repeat(20) { remote.slide("strip:volume", (it + 1) / 20f) } // a burst, like a fast drag
        withTimeout(TIMEOUT_MS) { while (slides.lastOrNull()?.second != 1f) delay(10) }
        assertTrue("burst must be throttled, got ${slides.size}", slides.size < 20)
        val echoed = withTimeout(TIMEOUT_MS) {
            remote.strip.first { (it?.controls?.single() as? StripItem.Slider)?.value == 1f }
        }
        assertEquals(1f, (echoed!!.controls.single() as StripItem.Slider).value)
    }

    @Test
    fun `disconnecting clears the strip`() = runBlocking {
        store.saveToken(desktop, "srv-1", ISSUED_TOKEN)
        server.enqueue(companion(strip = STRIP))
        remote.connect(desktop)
        withTimeout(TIMEOUT_MS) { remote.strip.first { it != null } }
        remote.disconnect()
        assertNull(remote.strip.value)
    }

    private suspend inline fun <reified T : ConnectionState> awaitState(crossinline extra: (T) -> Boolean = { true }): T =
        withTimeout(TIMEOUT_MS) { remote.state.first { it is T && extra(it) } as T }

    /** A minimal companion implementing the server side of PROTOCOL.md for these scenarios. */
    private fun companion(
        dropAfterLayout: Boolean = false,
        image: ByteArray? = null,
        served: ByteArray? = image,
        strip: String? = null,
        switchDecksOnPress: Boolean = false,
    ): MockResponse =
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            // Acknowledge the phone's close as the real companion does, so MockWebServer can shut down.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = Json.parseToJsonElement(text).jsonObject
                fun field(name: String) = message[name]?.jsonPrimitive?.content
                when (field("type")) {
                    "pair" -> if (field("code") == GOOD_CODE) welcome(webSocket, ISSUED_TOKEN) else reject(webSocket, "BAD_CODE", 4004)
                    "hello" -> if (field("token") == ISSUED_TOKEN) welcome(webSocket, null) else reject(webSocket, "PAIRING_REQUIRED", 4003)
                    "slide" -> {
                        val id = field("id")!!
                        val value = field("value")!!.toFloat()
                        slides += id to value
                        webSocket.send("""{"type":"sliderValue","id":"$id","value":$value}""")
                    }
                    "getImage" -> {
                        imageRequests.incrementAndGet()
                        val data = Base64.getEncoder().encodeToString(served)
                        webSocket.send("""{"type":"image","hash":"${field("hash")}","mime":"image/png","data":"$data"}""")
                    }
                    "press" -> if (switchDecksOnPress) {
                        webSocket.send(LAYOUT)
                        webSocket.send(imageLayout().replace("\"label\":\"Mute\"", "\"label\":\"Muted\""))
                    } else {
                        webSocket.send(
                            """{"type":"pressResult","requestId":"${field("requestId")}","keyId":"${field("keyId")}","ok":true,"message":"Muted"}""",
                        )
                    }
                }
            }

            private fun welcome(webSocket: WebSocket, token: String?) {
                val tokenJson = token?.let { ""","token":"$it"""" } ?: ""
                webSocket.send("""{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake Companion"$tokenJson}""")
                webSocket.send(imageLayout())
                if (strip != null) webSocket.send(strip)
                if (dropAfterLayout) webSocket.close(1001, "going away")
            }

            private fun imageLayout(): String =
                if (image == null) LAYOUT else LAYOUT.replace("\"label\":\"Mute\"", "\"label\":\"Mute\",\"image\":\"${sha256Hex(image)}\"")

            private fun reject(webSocket: WebSocket, code: String, closeCode: Int) {
                webSocket.send("""{"type":"error","code":"$code","message":"no"}""")
                webSocket.close(closeCode, code)
            }
        }).build()

    private companion object {
        const val GOOD_CODE = "123456"
        const val ISSUED_TOKEN = "tok-abc"
        const val TIMEOUT_MS = 5_000L
        const val STRIP = """{"type":"strip","controls":[{"kind":"slider","id":"strip:volume","label":"Volume","icon":"volume","value":0.3,"step":0.0625}]}"""
        val PICTURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
        const val LAYOUT = """{"type":"layout","profile":{"name":"P","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"mute","slot":0,"label":"Mute"}]}]}}"""
    }
}
