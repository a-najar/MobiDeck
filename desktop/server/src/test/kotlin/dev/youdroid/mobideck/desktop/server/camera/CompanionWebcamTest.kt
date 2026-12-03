package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtensionLink
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.type
import java.net.BindException
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * [CompanionWebcam]: the window's view of the running server's camera (companion.ts `cameraStatus` /
 * `setWebcamWindowOpen`), and how [DesktopCompanion] runs one camera per server run.
 */
class CompanionWebcamTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 7)
    private val root = Files.createTempDirectory("mobideck-webcam-")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val companions = mutableListOf<DesktopCompanion>()
    private val warnings = Collections.synchronizedList(mutableListOf<String>())
    private val logger = object : ServerLogger {
        override fun info(message: String) = Unit

        override fun warn(message: String) {
            warnings += message
        }

        override fun error(message: String) = Unit
    }

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        companions.forEach { it.stop() }
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    /** An MJPEG server stand-in: what the companion does with it, not HTTP (that is CAMERA-IO's MjpegServerTest). */
    private class StubMjpeg(override val port: Int, val feed: CameraFeed) : MjpegServer {
        @Volatile var closed = false
        override val pageUrl = "http://127.0.0.1:$port/webcam"
        override val streamUrl = "http://127.0.0.1:$port/webcam.mjpg"

        override fun viewers() = 0

        override fun droppedFrames() = 0L

        override suspend fun close() {
            closed = true
        }
    }

    private fun companion(camera: CameraEdges?) = DesktopCompanion(
        config = ServerConfig(port = ServerSocket(0).use { it.localPort }, home = root.resolve("home"), host = "127.0.0.1"),
        edges = CompanionEdges(FakeCommandBuilder(), RecordingActionRunner(), FakeDiscovery(), platform = Platform.Mac, logger = logger, camera = camera),
        scope = scope,
        handshakeTimeoutMs = 2_000,
    ).also { companions += it }

    private suspend fun pairCameraPhone(port: Int, code: String?): Pair<TestWsClient, JsonObject> {
        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f","deviceName":"Pixel","code":"$code","features":["camera"]}""")
        return client to client.next()
    }

    private suspend fun TestWsClient.nextDemand(): JsonObject {
        var message = next()
        while (message.type != "cameraDemand") message = next()
        return message
    }

    // ---- the companion (companion.ts: one camera per server run) ----

    @Test
    fun `the companion advertises camera, starts the link and the OBS stream with the server, and shows the card`(): Unit = runBlocking {
        val links = Collections.synchronizedList(mutableListOf<Pair<Int, FakeCameraExtensionLink>>())
        val streams = Collections.synchronizedList(mutableListOf<StubMjpeg>())
        val edges = CameraEdges(
            ports = CameraPorts(extension = 17719, mjpeg = 17720),
            extensionLink = { port -> FakeCameraExtensionLink().also { links += port to it } },
            mjpeg = { feed, port -> StubMjpeg(port, feed).also { streams += it } },
        )
        val companion = companion(edges)
        assertNull(companion.webcam.status.value, "stopped: no card")
        companion.start()
        val running = assertIs<ServerStatus.Running>(companion.status.value)
        val (port, link) = links.single()
        assertEquals(17719, port)
        assertTrue(link.started)
        assertEquals(17720, streams.single().port)
        assertEquals("http://127.0.0.1:17720/webcam", companion.webcam.status.value?.streamUrl)

        // The stream's feed is the service: a viewer is demand the phones hear.
        val (client, welcome) = pairCameraPhone(running.port, companion.pairingCode.value)
        assertEquals(JsonArray(listOf("gestures", "profiles", "camera", "relay").map(::JsonPrimitive)), welcome["features"])
        assertEquals("false", client.nextDemand()["want"].toString())
        val viewer = streams.single().feed.addLocalConsumer(LocalCameraConsumer.Viewer)
        assertEquals("true", client.nextDemand()["want"].toString())
        assertEquals(1, companion.webcam.status.value?.streamViewers)
        viewer.release()
        client.close()

        companion.stop()
        assertNull(companion.webcam.status.value, "stopped: no card")
        assertTrue(link.closed)
        assertTrue(streams.single().closed)

        // A restart gets a fresh link and stream.
        companion.start()
        assertEquals(2, links.size)
        assertTrue(links[1].second.started)
        assertEquals(2, streams.size)
        assertNotNull(companion.webcam.status.value)
    }

    @Test
    fun `a taken MJPEG port only costs the OBS route`(): Unit = runBlocking {
        val edges = CameraEdges(ports = CameraPorts(extension = 17719, mjpeg = 17720), mjpeg = { _, port -> throw BindException("Address already in use: $port") })
        val companion = companion(edges)
        companion.start()
        assertIs<ServerStatus.Running>(companion.status.value)
        val status = assertNotNull(companion.webcam.status.value)
        assertNull(status.streamUrl)
        assertTrue(warnings.any { it == "Webcam: port 17720 is already in use; the local stream for OBS is off." }, warnings.toString())
    }

    @Test
    fun `a start that fails on a taken port releases its camera service and link`(): Unit = runBlocking {
        val links = Collections.synchronizedList(mutableListOf<FakeCameraExtensionLink>())
        val edges = CameraEdges(
            ports = CameraPorts(extension = 17719, mjpeg = 17720),
            extensionLink = { FakeCameraExtensionLink().also { links += it } },
            mjpeg = { feed, port -> StubMjpeg(port, feed) },
        )
        ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { taken ->
            val companion = DesktopCompanion(
                config = ServerConfig(port = taken.localPort, home = root.resolve("home"), host = "127.0.0.1"),
                edges = CompanionEdges(FakeCommandBuilder(), RecordingActionRunner(), FakeDiscovery(), platform = Platform.Mac, logger = logger, camera = edges),
                scope = scope,
            ).also { companions += it }
            repeat(2) {
                companion.start()
                assertEquals(ServerStatus.PortInUse(taken.localPort), companion.status.value)
                assertFalse(companion.holdsCameraForTests, "after failed start ${it + 1}")
            }
            assertEquals(2, links.size)
            assertTrue(links.all { it.closed }, "every failed start closed its link")
            assertNull(companion.webcam.status.value)
        }
    }

    @Test
    fun `without camera edges - no camera feature and no card`(): Unit = runBlocking {
        val companion = companion(camera = null)
        assertSame<WebcamApi>(NoWebcamApi, companion.webcam)
        companion.start()
        val running = assertIs<ServerStatus.Running>(companion.status.value)
        assertNull(companion.webcam.status.value)
        val (client, welcome) = pairCameraPhone(running.port, companion.pairingCode.value)
        assertEquals(JsonArray(listOf("gestures", "profiles", "relay").map(::JsonPrimitive)), welcome["features"])
        client.close()
    }

    // ---- CompanionWebcam ----

    private fun service() = DefaultCameraService(FakeCameraExtensionLink().apply { connect() }, FakeClock(0))

    @Test
    fun `no card while detached, the service's status while attached`() {
        val webcam = CompanionWebcam()
        assertNull(webcam.status.value)
        val camera = service()
        webcam.attach(camera)
        assertEquals(camera.status.value, webcam.status.value)
        camera.setStreamUrl("http://127.0.0.1:7720/webcam")
        assertEquals("http://127.0.0.1:7720/webcam", webcam.status.value?.streamUrl)
        webcam.detach()
        assertNull(webcam.status.value)
        camera.setStreamUrl(null)
        assertNull(webcam.status.value, "a detached service no longer reaches the card")
    }

    @Test
    fun `an open window holds one Window consumer, idempotently`() {
        val webcam = CompanionWebcam()
        val camera = service()
        webcam.attach(camera)
        webcam.setWindowOpen(true)
        webcam.setWindowOpen(true)
        assertTrue(camera.status.value.windowOpen)
        assertEquals(CameraDemand.LOCAL, camera.demand.value)
        assertEquals(true, webcam.status.value?.windowOpen)
        webcam.setWindowOpen(false)
        webcam.setWindowOpen(false)
        assertFalse(camera.status.value.windowOpen)
        assertFalse(camera.demand.value.want)
    }

    @Test
    fun `the window stays demand across a server restart, and a stopped server keeps no demand`() {
        val webcam = CompanionWebcam()
        webcam.setWindowOpen(true) // opened while stopped: nothing to ask yet
        val first = service()
        webcam.attach(first)
        assertTrue(first.demand.value.want)
        webcam.detach()
        assertFalse(first.demand.value.want, "the stopped server's consumer is released")
        val second = service()
        webcam.attach(second)
        assertTrue(second.demand.value.want)
        assertEquals(true, webcam.status.value?.windowOpen)
    }

    @Test
    fun `frames and the latest frame come from the attached service, subscribers survive restarts`() {
        val webcam = CompanionWebcam()
        val got = Collections.synchronizedList(mutableListOf<ByteArray>())
        val subscription = webcam.subscribeFrames { got += it }
        assertNull(webcam.latestFrame())
        val first = service()
        webcam.attach(first)
        webcam.setWindowOpen(true)
        first.streamStarted(CameraSource("Pixel 9", CameraFacing.Back))
        assertTrue(first.frame(jpeg))
        assertSame(jpeg, got.single())
        assertSame(jpeg, assertNotNull(webcam.latestFrame()).jpeg)
        webcam.detach()
        first.frame(jpeg)
        assertEquals(1, got.size, "a detached service's frames are not forwarded")
        assertNull(webcam.latestFrame())

        val second = service()
        webcam.attach(second)
        second.streamStarted(CameraSource("Pixel 9", CameraFacing.Front))
        second.frame(jpeg)
        assertEquals(2, got.size)
        subscription.release()
        second.frame(jpeg)
        assertEquals(2, got.size)
    }
}
