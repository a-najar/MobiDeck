package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.DeckServer
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtensionLink
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingRelaySessions
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.relay.NoRelaySessions
import dev.youdroid.mobideck.desktop.server.relay.RelaySessions
import dev.youdroid.mobideck.desktop.server.relay.RelayWsClient
import dev.youdroid.mobideck.desktop.server.relay.until
import dev.youdroid.mobideck.desktop.server.session.DeckSessions
import dev.youdroid.mobideck.desktop.server.session.str
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.protocol.ServerFeatureNames
import dev.youdroid.mobideck.protocol.relay.Mdx1
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

/**
 * Ports desktop-companion/src/server-camera.test.ts: v1.5 camera over real WebSockets on an
 * ephemeral 127.0.0.1 port. The extension is a [FakeCameraExtensionLink] (the loopback link itself is
 * CAMERA-IO's, tested against `FakeCameraExtension`); nothing binds 7710 / 7719 / 7720 or touches a
 * camera. The "JPEGs" are byte strings that start with FF D8.
 */
class ServerCameraTest {
    private val phoneA = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val phoneB = "7a0b1c2d-3e4f-4a5b-8c6d-7e8f9a0b1c2d"
    private val cameraClient = """["keyState","camera"]"""
    private val self = ServerIdentity("b1d0c0de-0000-4000-8000-000000000001", "Test Mac")
    private val pairing = PairingService(InMemoryDeviceStore())
    private val dir: Path = Files.createTempDirectory("mobideck-camera-")
    private val clients = mutableListOf<RelayWsClient>()
    private val ext = FakeCameraExtensionLink().apply { connect() }
    private lateinit var camera: DefaultCameraService
    private lateinit var sessions: DeckSessions
    private lateinit var server: DeckServer

    private val builder = CommandBuilder { action, _ -> BuildResult.Ok(listOf(Command("run", listOf(action.toString())))) }

    private val profile = (
        parseConfigText(
            """{"name":"Cam","columns":1,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"k","slot":0,"label":"K","action":{"type":"text","text":"k"}}]}]}""",
        ) as ConfigResult.Ok
        ).config

    private suspend fun start(withCamera: Boolean = true, relay: RelaySessions = NoRelaySessions) {
        camera = DefaultCameraService(ext)
        val features = DeckSessions.DEFAULT_FEATURES +
            (if (withCamera) listOf(ServerFeatureNames.CAMERA) else emptyList()) +
            (if (relay.available) listOf(ServerFeatureNames.RELAY) else emptyList())
        sessions = DeckSessions(
            identity = self,
            pairing = pairing,
            config = profile,
            execution = ActionExecution(builder, RecordingActionRunner(), Platform.Mac),
            platform = if (withCamera) Platform.Mac else Platform.Windows,
            features = features,
            relay = relay,
            camera = if (withCamera) camera else null,
        )
        var attempt = 0
        while (true) {
            server = DeckServer(ServerConfig(port = java.net.ServerSocket(0).use { it.localPort }, home = dir, host = "127.0.0.1"), sessions)
            try {
                server.start()
                break
            } catch (e: java.net.BindException) {
                if (++attempt == 5) throw e
            }
        }
    }

    @AfterTest
    fun tearDown() = runBlocking {
        clients.forEach { it.close() }
        if (::server.isInitialized) server.stop()
        if (::camera.isInitialized) camera.close()
        dir.toFile().deleteRecursively()
        Unit
    }

    private class Connected(val client: RelayWsClient, val welcome: JsonObject, val demand: JsonObject?)

    /** Pairs a phone; a camera-capable one also gets (and here consumes) the current cameraDemand. */
    private suspend fun connect(deviceId: String, deviceName: String, features: String = cameraClient): Connected {
        val client = RelayWsClient.connect(server.boundPort!!).also { clients += it }
        client.send("""{"type":"pair","v":1,"deviceId":"$deviceId","deviceName":"$deviceName","code":"${pairing.code}","features":$features}""")
        val welcome = client.next()
        assertEquals("welcome", welcome.type)
        assertEquals("layout", client.next().type)
        if ("camera" !in features || ServerFeatureNames.CAMERA !in sessions.features()) return Connected(client, welcome, null)
        val demand = client.next()
        assertEquals("cameraDemand", demand.type)
        return Connected(client, welcome, demand)
    }

    /** The next message of [type], skipping others. */
    private suspend fun nextOf(client: RelayWsClient, type: String): JsonObject {
        while (true) {
            val message = client.next(2_000)
            if (message.type == type) return message
        }
    }

    private fun JsonObject.want(): Boolean = this["want"]!!.jsonPrimitive.boolean

    private fun demandJson(want: Boolean, width: Int, height: Int, fps: Int): JsonObject =
        Json.parseToJsonElement("""{"type":"cameraDemand","want":$want,"width":$width,"height":$height,"fps":$fps}""") as JsonObject

    private suspend fun demandOn(vararg phones: RelayWsClient) {
        ext.demand(CameraDemand(true, 1280, 720, 30))
        for (phone in phones) assertTrue(nextOf(phone, "cameraDemand").want())
    }

    private suspend fun startStreaming(client: RelayWsClient, facing: CameraFacing = CameraFacing.Back) {
        client.send("""{"type":"cameraStatus","streaming":true,"facing":"${facing.wire}"}""")
        until(2_000, "streaming ${facing.wire}") { camera.status.value.streaming?.facing == facing }
    }

    private fun jpeg(size: Int, fill: Int = 1): ByteArray = ByteArray(size) { fill.toByte() }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xD8.toByte()
    }

    @Test
    fun `advertises camera and tells camera-capable phones the demand on connect (and only them)`() = runBlocking {
        start()
        val a = connect(phoneA, "Pixel 9")
        assertEquals(JsonArray(listOf(JsonPrimitive("gestures"), JsonPrimitive("camera"))), a.welcome["features"])
        assertEquals(demandJson(false, 1280, 720, 30), a.demand)

        val old = connect(phoneB, "Old phone", """["keyState"]""")
        ext.demand(CameraDemand(true, 1920, 1080, 24))
        assertEquals(demandJson(true, 1920, 1080, 24), nextOf(a.client, "cameraDemand"))
        assertTrue(old.client.quiet())
    }

    @Test
    fun `forwards the streaming phone's JPEGs byte-for-byte and names it as the source`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        demandOn(client)
        startStreaming(client)
        until(2_000, "source") { ext.sources.lastOrNull() == "Pixel 9" }
        val frames = listOf(jpeg(1000, 3), jpeg(200_000, 4), jpeg(1024 * 1024, 5)) // 1 MiB exactly is allowed
        for (frame in frames) client.sendBinary(frame)
        until(2_000, "3 frames") { ext.sentFrames.size == 3 }
        frames.forEachIndexed { i, frame -> assertContentEquals(frame, ext.sentFrames[i]) }
        assertEquals(CameraSource("Pixel 9", CameraFacing.Back), camera.status.value.streaming)
        assertTrue(client.quiet()) // no error for good frames

        client.send("""{"type":"cameraStatus","streaming":false,"facing":"back"}""")
        until(2_000, "source cleared") { ext.sources.last() == null }
        client.sendBinary(jpeg(100))
        assertTrue(client.quiet())
        assertEquals(3, ext.sentFrames.size)
    }

    @Test
    fun `drops frames silently before cameraStatus and while no Mac app wants the camera`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        client.sendBinary(jpeg(100)) // not streaming
        startStreaming(client)
        client.sendBinary(jpeg(100)) // streaming, but demand.want is false
        assertTrue(client.quiet())
        assertEquals(0, ext.sentFrames.size)
    }

    @Test
    fun `drops oversized frames with at most one error per second - excess fps and non-JPEG silently`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        demandOn(client)
        startStreaming(client)

        client.sendBinary(jpeg(1024 * 1024 + 1))
        client.sendBinary(jpeg(1024 * 1024 + 10))
        val error = nextOf(client, "error")
        assertEquals("BAD_MESSAGE", error.str("code"))
        assertTrue("at most 1048576 bytes" in error.str("message")!!)
        assertTrue(client.quiet()) // the second oversized frame: no second error within 1 s

        repeat(40) { client.sendBinary(jpeg(64, it)) }
        until(2_000, "30 frames") { ext.sentFrames.size >= 30 }
        assertTrue(client.quiet(300))
        assertEquals(30, ext.sentFrames.size) // > 30 fps dropped, no error

        delay(1_100)
        // v1.6 binary dispatch: neither MDX1 nor FF D8 → dropped without an error.
        client.sendBinary("not a jpeg".encodeToByteArray())
        assertTrue(client.quiet(300))
        assertEquals(30, ext.sentFrames.size)
    }

    @Test
    fun `lets only one phone stream - the latest wins, the other is told want false, and gets it back later`() = runBlocking {
        start()
        val a = connect(phoneA, "Phone A").client
        val b = connect(phoneB, "Phone B").client
        demandOn(a, b)

        startStreaming(a)
        assertEquals(false, nextOf(b, "cameraDemand").want())
        startStreaming(b, CameraFacing.Front)
        assertEquals(false, nextOf(a, "cameraDemand").want())
        assertEquals(true, nextOf(b, "cameraDemand").want())
        assertEquals(CameraSource("Phone B", CameraFacing.Front), camera.status.value.streaming)

        a.sendBinary(jpeg(10, 0xaa)) // A is no longer the streamer: dropped silently
        b.sendBinary(jpeg(10, 0xbb))
        until(2_000, "B's frame") { ext.sentFrames.size == 1 }
        assertEquals(0xbb.toByte(), ext.sentFrames[0][2])

        b.close() // B goes away: A may stream again
        assertEquals(true, nextOf(a, "cameraDemand").want())
        until(2_000, "stream stopped") { camera.status.value.streaming == null }
    }

    @Test
    fun `two phones racing cameraStatus - the service always names the phone whose frames are accepted`() = runBlocking {
        start()
        val a = connect(phoneA, "Phone A").client
        val b = connect(phoneB, "Phone B").client
        demandOn(a, b)
        repeat(8) { round ->
            // Both claim the camera at the same moment (each session is read on its own coroutine).
            listOf(a, b).map { phone -> launch(kotlinx.coroutines.Dispatchers.IO) { phone.send("""{"type":"cameraStatus","streaming":true,"facing":"back"}""") } }.forEach { it.join() }
            delay(150)
            val before = ext.sentFrames.size
            a.sendBinary(jpeg(10, 0xaa))
            b.sendBinary(jpeg(10, 0xbb))
            until(2_000, "one phone's frame (round $round)") { ext.sentFrames.size > before }
            delay(50)
            assertEquals(before + 1, ext.sentFrames.size, "only the streamer's frame is accepted (round $round)")
            val accepted = if (ext.sentFrames.last()[2] == 0xaa.toByte()) "Phone A" else "Phone B"
            assertEquals(accepted, camera.status.value.streaming?.deviceName, "the card names the streamer (round $round)")
            assertEquals(accepted, ext.sources.last(), "the extension is told the streamer (round $round)")
        }
    }

    @Test
    fun `a revoked streamer stops the stream and the others may stream again`() = runBlocking {
        start()
        val a = connect(phoneA, "Phone A").client
        val b = connect(phoneB, "Phone B").client
        demandOn(a, b)
        startStreaming(b)
        assertEquals(false, nextOf(a, "cameraDemand").want())
        pairing.revoke(phoneB)
        sessions.disconnectDevice(phoneB)
        assertEquals("PAIRING_REQUIRED", nextOf(b, "error").str("code"))
        assertNull(camera.status.value.streaming)
        assertEquals(true, nextOf(a, "cameraDemand").want())
        assertEquals(listOf(null, "Phone B", null), ext.sources.toList())
    }

    @Test
    fun `keeps the text limit at 64 KiB (1009) and closes 4001 on binary before authentication`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        client.send("""{"type":"press","keyId":"k","requestId":"${"x".repeat(70 * 1024)}"}""")
        assertEquals(1009, client.closedCode())

        val stranger = RelayWsClient.connect(server.boundPort!!).also { clients += it }
        stranger.sendBinary(jpeg(100))
        assertEquals("BAD_MESSAGE", stranger.next().str("code"))
        assertEquals(4001, stranger.closedCode())
    }

    @Test
    fun `binary frames over 2 MiB close 1009`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        client.sendBinary(jpeg(2 * 1024 * 1024 + 1))
        assertEquals(1009, client.closedCode())
    }

    @Test
    fun `cameraStatus is validated and needs the camera feature`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        client.send("""{"type":"cameraStatus","streaming":"yes","facing":"back"}""")
        assertEquals("BAD_MESSAGE", nextOf(client, "error").str("code"))
        client.send("""{"type":"cameraStatus","streaming":true,"facing":"side"}""")
        assertEquals("BAD_MESSAGE", nextOf(client, "error").str("code"))

        demandOn(client)
        startStreaming(client)
        sessions.setFeatures(listOf("gestures")) // e.g. a future switch turns the camera off: the stream ends
        assertEquals(JsonArray(listOf(JsonPrimitive("gestures"))), nextOf(client, "features")["features"])
        assertNull(camera.status.value.streaming)
        client.send("""{"type":"cameraStatus","streaming":true,"facing":"back"}""")
        assertEquals("FEATURE_DISABLED", nextOf(client, "error").str("code"))
        client.sendBinary(jpeg(100))
        assertTrue(client.quiet())
        assertEquals(0, ext.sentFrames.size)

        sessions.setFeatures(listOf("gestures", "camera"))
        nextOf(client, "features")
        assertEquals(true, nextOf(client, "cameraDemand").want())
    }

    @Test
    fun `cameraStatus over 10 per second is dropped quietly (one RATE_LIMITED)`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        repeat(12) { client.send("""{"type":"cameraStatus","streaming":${it % 2 == 0},"facing":"back"}""") }
        val error = nextOf(client, "error")
        assertEquals("RATE_LIMITED", error.str("code"))
        assertTrue("cameraStatus" in error.str("message")!!)
        assertTrue(client.quiet())
    }

    @Test
    fun `local consumers (Webcam window, stream viewers) are demand too - frames reach them but not the idle extension`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        val local = java.util.Collections.synchronizedList(mutableListOf<ByteArray>())
        camera.subscribeFrames { local += it }
        val closeWindow = camera.addLocalConsumer(LocalCameraConsumer.Window)
        assertEquals(demandJson(true, 1280, 720, 30), nextOf(client, "cameraDemand"))
        startStreaming(client)
        val frame = jpeg(4000, 6)
        client.sendBinary(frame)
        until(2_000, "local frame") { local.size == 1 }
        assertContentEquals(frame, local[0])
        assertEquals(0, ext.sentFrames.size, "the extension did not ask, so it gets nothing")
        // The extension asks with its own format: it wins, and now gets the frames too.
        ext.demand(CameraDemand(true, 1920, 1080, 24))
        assertEquals(demandJson(true, 1920, 1080, 24), nextOf(client, "cameraDemand"))
        client.sendBinary(frame)
        until(2_000, "both") { ext.sentFrames.size == 1 && local.size == 2 }
        ext.demand(CameraDemand(false, 1920, 1080, 24))
        assertEquals(demandJson(true, 1280, 720, 30), nextOf(client, "cameraDemand"))
        closeWindow.release()
        assertEquals(false, nextOf(client, "cameraDemand").want())
    }

    @Test
    fun `tells phones want false when the extension goes away`() = runBlocking {
        start()
        val client = connect(phoneA, "Pixel 9").client
        demandOn(client)
        ext.disconnect()
        assertEquals(false, nextOf(client, "cameraDemand").want())
        assertEquals(false, camera.status.value.extensionConnected)
    }

    @Test
    fun `v1_6 dispatch - MDX1 frames still reach the relay next to camera frames`() = runBlocking {
        val relay = RecordingRelaySessions()
        start(relay = relay)
        val client = connect(phoneA, "Pixel 9", """["camera","relay"]""").client
        demandOn(client)
        startStreaming(client)
        val chunk = Mdx1.encode("0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b", 0, 0, ByteArray(1024) { 1 })
        client.sendBinary(chunk)
        client.sendBinary(jpeg(50))
        until(2_000, "both routes") {
            ext.sentFrames.size == 1 && relay.events.any { it is RecordingRelaySessions.Event.Frame }
        }
        assertEquals(chunk.size, relay.events.filterIsInstance<RecordingRelaySessions.Event.Frame>().single().size)
        assertContentEquals(jpeg(50), ext.sentFrames.single())
    }

    @Test
    fun `without the camera - not advertised, cameraStatus FEATURE_DISABLED, binary frames dropped silently`() = runBlocking {
        start(withCamera = false)
        val (client, welcome) = connect(phoneA, "Pixel 9").let { it.client to it.welcome }
        assertEquals(JsonArray(listOf(JsonPrimitive("gestures"))), welcome["features"])
        assertTrue(client.quiet()) // no cameraDemand
        client.send("""{"type":"cameraStatus","streaming":true,"facing":"back"}""")
        assertEquals("FEATURE_DISABLED", client.next().str("code"))
        client.sendBinary(jpeg(100))
        assertTrue(client.quiet())
    }
}
