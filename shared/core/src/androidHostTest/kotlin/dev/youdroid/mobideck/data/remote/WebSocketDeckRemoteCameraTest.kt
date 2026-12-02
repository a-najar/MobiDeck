package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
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
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** v1.5 camera over real sockets against a scripted companion. No camera involved: frames are byte arrays. */
open class WebSocketDeckRemoteCameraTest {

    /** `WebSocketDeckRemoteCameraKtorTest` overrides this to run every case on the common Ktor client. */
    protected open val transportKind: TestTransport get() = TestTransport.OkHttp
    private val transport by lazy { transportKind.open() }

    private val server = MockWebServer()
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = InMemoryPairingStore()
    private val texts = CopyOnWriteArrayList<String>()
    private val binaries = CopyOnWriteArrayList<ByteArray>()
    private lateinit var remote: WebSocketDeckRemote
    private lateinit var desktop: DesktopEndpoint
    @Volatile private var peer: WebSocket? = null

    @Before
    fun setUp() {
        server.start()
        desktop = DesktopEndpoint(server.hostName, server.port, "Test Mac")
        store.saveToken(desktop, "srv-1", "tok-abc")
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
    fun `hello lists camera and cameraDemand reaches the port, clamped`() = runBlocking {
        server.enqueue(companion(features = """["camera"]"""))
        connect()
        assertTrue(texts.first().contains("\"camera\""))
        peer!!.send("""{"type":"cameraDemand","want":true,"width":1920,"height":1080,"fps":60}""")
        assertEquals(CameraDemand(true, 1920, 1080, 30), withTimeout(TIMEOUT_MS) { remote.cameraDemand.first { it.want } })
        peer!!.send("""{"type":"cameraDemand","want":false,"width":1280,"height":720,"fps":30}""")
        assertEquals(CameraDemand.NONE, withTimeout(TIMEOUT_MS) { remote.cameraDemand.first { !it.want } })
    }

    @Test
    fun `frames go out as binary only after cameraStatus streaming and while wanted`() = runBlocking {
        server.enqueue(companion(features = """["camera"]"""))
        connect()
        val frame = jpeg(5_000)
        assertFalse(remote.sendCameraFrame(frame)) // not streaming, not wanted
        peer!!.send("""{"type":"cameraDemand","want":true,"width":1280,"height":720,"fps":30}""")
        withTimeout(TIMEOUT_MS) { remote.cameraDemand.first { it.want } }
        assertFalse(remote.sendCameraFrame(frame)) // wanted, but no cameraStatus yet

        remote.setCameraStreaming(true, CameraFacing.Front)
        assertTrue(remote.sendCameraFrame(frame))
        assertFalse(remote.sendCameraFrame(byteArrayOf(1, 2, 3))) // not a JPEG
        assertFalse(remote.sendCameraFrame(jpeg(1024 * 1024 + 1))) // over 1 MiB
        withTimeout(TIMEOUT_MS) { while (binaries.isEmpty()) delay(10) }
        assertArrayEquals(frame, binaries.single())
        assertEquals("""{"type":"cameraStatus","streaming":true,"facing":"front"}""", texts.last { it.contains("cameraStatus") })

        remote.setCameraStreaming(false, CameraFacing.Front)
        assertFalse(remote.sendCameraFrame(frame))
        withTimeout(TIMEOUT_MS) { while (texts.none { it.contains("\"streaming\":false") }) delay(10) }
    }

    @Test
    fun `nothing camera-related is sent without the feature, and losing it stops the stream`() = runBlocking {
        server.enqueue(companion(features = """["gestures"]"""))
        connect()
        remote.setCameraStreaming(true, CameraFacing.Back)
        peer!!.send("""{"type":"features","features":["gestures","camera"]}""")
        withTimeout(TIMEOUT_MS) { remote.serverFeatures.first { "camera" in it } }
        peer!!.send("""{"type":"cameraDemand","want":true}""")
        withTimeout(TIMEOUT_MS) { remote.cameraDemand.first { it.want } }
        assertFalse(remote.sendCameraFrame(jpeg(100))) // the earlier status was never sent

        remote.setCameraStreaming(true, CameraFacing.Back)
        assertTrue(remote.sendCameraFrame(jpeg(100)))
        peer!!.send("""{"type":"features","features":["gestures"]}""")
        withTimeout(TIMEOUT_MS) { remote.cameraDemand.first { !it.want } }
        assertFalse(remote.sendCameraFrame(jpeg(100)))
        delay(100)
        assertEquals(1, texts.count { it.contains("cameraStatus") })
    }

    @Test
    fun `disconnecting resets the demand`() = runBlocking {
        server.enqueue(companion(features = """["camera"]"""))
        connect()
        peer!!.send("""{"type":"cameraDemand","want":true}""")
        withTimeout(TIMEOUT_MS) { remote.cameraDemand.first { it.want } }
        remote.disconnect()
        assertEquals(CameraDemand.NONE, remote.cameraDemand.value)
    }

    private suspend fun connect() {
        remote.connect(desktop)
        withTimeout(TIMEOUT_MS) { remote.state.first { it is ConnectionState.Connected } }
        withTimeout(TIMEOUT_MS) { while (peer == null) delay(10) }
    }

    private fun jpeg(size: Int) = ByteArray(size) { 7 }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xD8.toByte()
    }

    private fun companion(features: String): MockResponse =
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            // Acknowledge the phone's close as the real companion does, so MockWebServer can shut down.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                texts += text
                val type = Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content
                if (type == "hello") {
                    webSocket.send("""{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake","features":$features}""")
                    webSocket.send(LAYOUT)
                    peer = webSocket
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                binaries += bytes.toByteArray()
            }
        }).build()

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val LAYOUT = """{"type":"layout","profile":{"name":"P","columns":1,"rows":1,"pages":[{"id":"main","name":"Main","keys":[]}]}}"""
    }
}
