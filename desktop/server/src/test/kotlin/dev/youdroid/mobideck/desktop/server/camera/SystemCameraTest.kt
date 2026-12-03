package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.systemEdges
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtension
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraFeed
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import java.net.InetAddress
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The real camera edges: macOS only, built lazily, on the ports they are given (never 7719 / 7720 here). */
class SystemCameraTest {
    @Test
    fun `no camera edges off macOS`() {
        assertNull(systemCameraEdges(Platform.Windows, ServerLogger.SILENT, CameraPorts(1, 2)))
        assertNull(systemCameraEdges(Platform.Unsupported, ServerLogger.SILENT, CameraPorts(1, 2)))
    }

    @Test
    fun `systemEdges carries the camera edges on macOS only`() {
        val scope = CoroutineScope(Job())
        assertNotNull(systemEdges(dryRun = true, logger = ServerLogger.SILENT, platform = Platform.Mac, scope = scope).camera)
        assertNull(systemEdges(dryRun = true, logger = ServerLogger.SILENT, platform = Platform.Unsupported, scope = scope).camera)
        scope.cancel()
    }

    @Test
    fun `on macOS - a socket link to the given extension port and the loopback MJPEG server with the bundled placeholder`() = runBlocking {
        FakeCameraExtension().use { ext ->
            val extPort = ext.listen()
            val edges = assertNotNull(systemCameraEdges(Platform.Mac, ServerLogger.SILENT, CameraPorts(extension = extPort, mjpeg = 0)))
            assertEquals(CameraPorts(extPort, 0), edges.ports)

            val link = edges.extensionLink(edges.ports.extension)
            assertIs<SocketCameraExtensionLink>(link)
            kotlinx.coroutines.delay(50)
            assertEquals(0, ext.connections, "a new link is not started")
            link.start()
            withTimeout(3_000) { link.state.first { it.connected } }
            ext.until { ext.controls().size == 2 }
            link.close()

            val server = assertNotNull(edges.mjpeg).start(FakeCameraFeed(), edges.ports.mjpeg)
            try {
                assertIs<LoopbackMjpegServer>(server)
                Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
                    socket.soTimeout = 3_000
                    socket.getOutputStream().apply { write("GET /webcam.mjpg HTTP/1.1\r\nHost: localhost\r\n\r\n".encodeToByteArray()); flush() }
                    val text = String(socket.getInputStream().readNBytes(400), Charsets.ISO_8859_1)
                    assertTrue(text.startsWith("HTTP/1.1 200 OK\r\n"), text)
                    assertTrue("--mobideckframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${LoopbackMjpegServerStarter.bundledPlaceholder().size}" in text, text)
                }
            } finally {
                server.close()
            }
        }
    }

    @Test
    fun `the ports come from the environment as in the reference`() {
        val env = mapOf("MOBIDECK_CAMERA_PORT" to "7741", "MOBIDECK_WEBCAM_HTTP_PORT" to "7742")
        assertEquals(CameraPorts(7741, 7742), CameraPorts.fromEnv { env[it] })
        assertEquals(CameraPorts(7719, 7720), CameraPorts.fromEnv { if (it == "MOBIDECK_WEBCAM_HTTP_PORT") "70000" else null })
    }
}
