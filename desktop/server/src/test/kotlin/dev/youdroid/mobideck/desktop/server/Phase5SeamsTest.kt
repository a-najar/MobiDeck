package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.camera.CameraDemand
import dev.youdroid.mobideck.desktop.server.camera.CameraEdges
import dev.youdroid.mobideck.desktop.server.camera.CameraFacing
import dev.youdroid.mobideck.desktop.server.camera.CameraLimits
import dev.youdroid.mobideck.desktop.server.camera.CameraPorts
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayDecoder
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayFrameType
import dev.youdroid.mobideck.desktop.server.camera.CameraRelayFraming
import dev.youdroid.mobideck.desktop.server.camera.CameraSource
import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import dev.youdroid.mobideck.desktop.server.camera.ExtensionLinkState
import dev.youdroid.mobideck.desktop.server.camera.LocalCameraConsumer
import dev.youdroid.mobideck.desktop.server.camera.NoCameraExtensionLink
import dev.youdroid.mobideck.desktop.server.camera.NoWebcamApi
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.companion.NoDiscovery
import dev.youdroid.mobideck.desktop.server.dev.HarnessCameraFlags
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtension
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtensionLink
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraFeed
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeWebcamApi
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.protocol.relay.Mdx1
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/** The phase-5 seams, fakes and stand-ins behave as their ports promise (the parallel agents rely on them). */
class Phase5SeamsTest {
    @Test
    fun fakeExtensionRecordsFramesAndSendsDemandOverRealLoopbackTcp() = runBlocking {
        FakeCameraExtension().use { ext ->
            val port = ext.listen()
            assertTrue(port != CameraPorts.DEFAULT_EXTENSION_PORT)
            Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                ext.until { ext.connected == 1 }
                val out = socket.getOutputStream()
                val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
                // Split mid-header: the fake decodes a byte stream, not writes.
                val bytes = CameraRelayFraming.hello() + CameraRelayFraming.source("Pixel") + CameraRelayFraming.encode(CameraRelayFrameType.JPEG, jpeg)
                out.write(bytes, 0, 3); out.flush()
                out.write(bytes, 3, bytes.size - 3); out.flush()
                ext.until { ext.jpegs().size == 1 }
                assertEquals(listOf("""{"hello":"mobideck","v":1}""", """{"source":"Pixel"}"""), ext.controls().map { it.toString() })
                assertContentEquals(jpeg, ext.jpegs().single())

                ext.sendDemand("""{"want":true,"width":1920,"height":1080,"fps":24}""")
                val input = socket.getInputStream()
                val decoder = CameraRelayDecoder()
                val buffer = ByteArray(256)
                val frames = decoder.push(buffer, 0, input.read(buffer))
                assertEquals(CameraDemand(true, 1920, 1080, 24), CameraRelayFraming.parseDemand(frames.single().payload))

                ext.dropConnections()
                ext.until { ext.connected == 0 }
                assertEquals(-1, input.read())
                assertEquals(1, ext.connections)
            }
        }
    }

    @Test
    fun fakeExtensionLinkResendsTheSourceOnConnectAndDropsFramesWhileDisconnected() {
        val link = FakeCameraExtensionLink()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        link.setSource("Pixel")
        assertFalse(link.sendFrame(jpeg), "not connected")
        link.connect()
        link.demand(CameraDemand.LOCAL)
        assertEquals(ExtensionLinkState(connected = true, demand = CameraDemand.LOCAL), link.state.value)
        assertTrue(link.sendFrame(jpeg))
        link.accepting = false
        assertFalse(link.sendFrame(jpeg), "backed up")
        link.setSource(null)
        link.disconnect()
        assertEquals(ExtensionLinkState(), link.state.value)
        assertEquals(listOf("Pixel", null), link.sources.toList())
        assertEquals(1, link.sentFrames.size)
        link.start(); link.close()
        assertTrue(link.started && link.closed)
    }

    @Test
    fun fakeFeedCountsConsumersOnceAndHandsFramesToSubscribers() {
        val feed = FakeCameraFeed(now = { 42L })
        val seen = mutableListOf<Int>()
        val subscription = feed.subscribeFrames { seen += it.size }
        val release = feed.addLocalConsumer(LocalCameraConsumer.Viewer)
        assertEquals(1, feed.consumers(LocalCameraConsumer.Viewer))
        release.release(); release.release()
        assertEquals(0, feed.consumers(LocalCameraConsumer.Viewer))
        feed.emit(ByteArray(3))
        subscription.release()
        feed.emit(ByteArray(4))
        assertEquals(listOf(3), seen)
        assertEquals(42L, feed.latestFrame()?.at)
        feed.stop()
        assertNull(feed.latestFrame())
    }

    @Test
    fun fakeWebcamApiRecordsTheWindowAndNoWebcamApiShowsNoCard() {
        val api = FakeWebcamApi(CameraStatus(streaming = CameraSource("Pixel", CameraFacing.Back)))
        api.setWindowOpen(true)
        assertTrue(api.status.value!!.windowOpen)
        api.setWindowOpen(false)
        assertEquals(listOf(true, false), api.windowCalls.toList())
        assertFalse(api.windowOpen)
        assertNull(NoWebcamApi.status.value)
        assertNull(NoWebcamApi.latestFrame())
    }

    @Test
    fun cameraDataMatchesTheProtocol() {
        assertEquals(CameraDemand(false, 1280, 720, 30), CameraDemand.NONE)
        assertEquals(CameraDemand(true, 1280, 720, 30), CameraDemand.LOCAL)
        val fixture = Json.parseToJsonElement(
            Files.readString(java.nio.file.Paths.get(System.getProperty("mobideck.fixtures") ?: "../../protocol/fixtures").resolve("server-to-client/camera-demand.json")),
        )
        assertEquals(fixture, Json.parseToJsonElement(RemoteProtocol.encode(CameraDemand(true, 1920, 1080, 30).toMessage())))
        assertEquals(CameraFacing.Back, CameraFacing.fromWire("back"))
        assertNull(CameraFacing.fromWire("Back"))
        // server.ts dispatch: FF D8 → camera, "MDX1" → relay; never both.
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        assertTrue(CameraLimits.isJpeg(jpeg))
        assertFalse(Mdx1.isRelayFrame(jpeg))
        val mdx1 = "MDX1".encodeToByteArray() + ByteArray(40)
        assertFalse(CameraLimits.isJpeg(mdx1))
        assertFalse(CameraLimits.isJpeg(byteArrayOf(0xFF.toByte())))
    }

    @Test
    fun cameraPortsFromTheEnvironmentAsTheReference() {
        assertEquals(CameraPorts(7719, 7720), CameraPorts.fromEnv { null })
        assertEquals(CameraPorts(7731, 7732), CameraPorts.fromEnv { mapOf("MOBIDECK_CAMERA_PORT" to "7731", "MOBIDECK_WEBCAM_HTTP_PORT" to " 7732 ")[it] })
        for (bad in listOf("", "0", "65536", "77.5", "abc", "7731d", "NaN")) {
            assertEquals(CameraPorts(), CameraPorts.fromEnv { if (it == "MOBIDECK_CAMERA_PORT" || it == "MOBIDECK_WEBCAM_HTTP_PORT") bad else null }, bad)
        }
        assertEquals(1000, CameraPorts.fromEnv { if (it == "MOBIDECK_CAMERA_PORT") "1e3" else null }.extension)
    }

    @Test
    fun harnessCameraFlagsUseDevPortsAndRefuseTheShippingOnes() {
        val defaults = HarnessCameraFlags.parse(arrayOf("--port", "7712")).getOrThrow()
        assertEquals(HarnessCameraFlags(CameraPorts(7721, 7722), fakeExtension = false), defaults)
        assertEquals(
            HarnessCameraFlags(CameraPorts(7731, 7732), fakeExtension = true),
            HarnessCameraFlags.parse(arrayOf("--camera-port", "7731", "--webcam-port", "7732", "--fake-extension")).getOrThrow(),
        )
        for (bad in listOf(arrayOf("--camera-port", "7719"), arrayOf("--webcam-port", "7720"), arrayOf("--camera-port", "7710"), arrayOf("--camera-port", "x"), arrayOf("--camera-port", "7722"))) {
            assertTrue(HarnessCameraFlags.parse(bad).isFailure, bad.joinToString(" "))
        }
    }

    @Test
    fun standInsDoNothingAndTheCompanionHasNoWebcamYet() {
        val link = NoCameraExtensionLink()
        link.start(); link.setSource("x")
        assertFalse(link.sendFrame(byteArrayOf(1)))
        assertEquals(ExtensionLinkState(), link.state.value)
        assertFalse(CameraEdges().extensionLink(1234).state.value.connected)
        val home = Files.createTempDirectory("p5-seams")
        val edges = CompanionEdges(FakeCommandBuilder(), RecordingActionRunner(), NoDiscovery("test"), camera = CameraEdges())
        assertNull(DesktopCompanion(ServerConfig(port = 1, home = home), edges).webcam.status.value)
    }
}
