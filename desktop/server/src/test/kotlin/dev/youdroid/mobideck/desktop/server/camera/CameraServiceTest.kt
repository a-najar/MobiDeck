package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtensionLink
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Ports desktop-companion/src/camera/service.test.ts over [FakeCameraExtensionLink] and a [FakeClock]. */
class CameraServiceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val wanted = CameraDemand(true, 1280, 720, 30)

    @AfterTest
    fun tearDown() = scope.cancel()

    /** Every distinct value [flow] takes from now on (the initial one included). */
    private fun <T> record(flow: StateFlow<T>): List<T> {
        val values = Collections.synchronizedList(mutableListOf<T>())
        scope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect { values += it } }
        return values
    }

    private fun connectedLink() = FakeCameraExtensionLink().apply { connect() }

    @Test
    fun `passes demand changes on (only real changes) and reports status`() {
        val link = connectedLink()
        val service = DefaultCameraService(link, FakeClock())
        val demands = record(service.demand)
        val statuses = record(service.status)
        link.demand(wanted)
        link.demand(wanted) // same again
        link.disconnect()
        assertEquals(listOf(false, true, false), demands.map { it.want })
        // initial, demand on, connection lost (a status change too)
        assertEquals(listOf(true to false, true to true, false to false), statuses.map { it.extensionConnected to it.extensionWants })
        assertEquals(CameraStatus(), service.status.value)
    }

    @Test
    fun `names the streaming phone to the extension and clears it when the stream stops`() {
        val link = connectedLink()
        val service = DefaultCameraService(link, FakeClock())
        service.streamStarted(CameraSource("Pixel 9", CameraFacing.Back))
        service.streamStarted(CameraSource("Pixel 9", CameraFacing.Back)) // unchanged
        service.streamStarted(CameraSource("Pixel 9", CameraFacing.Front))
        assertEquals(CameraSource("Pixel 9", CameraFacing.Front), service.status.value.streaming)
        service.streamStopped()
        service.streamStopped()
        // connect() re-sent null first; the link (as relay-client.ts) only writes a source when it changes.
        assertEquals(listOf(null, "Pixel 9", null), link.sources.toList())
        assertNull(service.status.value.streaming)
    }

    @Test
    fun `counts forwarded frames per second and reports the rate about once a second`() {
        val link = connectedLink()
        val clock = FakeClock(0)
        link.demand(wanted)
        val service = DefaultCameraService(link, clock)
        service.streamStarted(CameraSource("Pixel 9", CameraFacing.Back))
        val statuses = record(service.status)
        for (i in 0 until 30) {
            clock.now = 1000L + i * 33
            assertTrue(service.frame(jpeg))
        }
        clock.now = 2001 // a frame a second after the last report: the window hears the rate
        assertTrue(service.frame(jpeg))
        assertEquals(30, service.status.value.fps)
        assertTrue(statuses.size - 1 <= 2, "rate reported at most ~1/s (${statuses.size - 1})")
        link.accepting = false
        clock.now = 3100
        assertFalse(service.frame(jpeg)) // dropped frames don't count
        assertEquals(0, service.status.value.fps)
    }

    @Test
    fun `the demand is the union of the extension, the Webcam window and stream viewers`() {
        val link = connectedLink()
        val service = DefaultCameraService(link, FakeClock())
        val demands = record(service.demand)
        assertFalse(service.demand.value.want)

        val closeWindow = service.addLocalConsumer(LocalCameraConsumer.Window)
        assertEquals(CameraDemand.LOCAL, service.demand.value)
        val viewerA = service.addLocalConsumer(LocalCameraConsumer.Viewer)
        val viewerB = service.addLocalConsumer(LocalCameraConsumer.Viewer)
        assertEquals(true to 2, service.status.value.windowOpen to service.status.value.streamViewers)
        assertEquals(2, demands.size, "more local consumers are not a new demand")

        // The extension asks for its own format: it takes precedence over the local default.
        link.demand(CameraDemand(true, 1920, 1080, 24))
        assertEquals(CameraDemand(true, 1920, 1080, 24), service.demand.value)
        assertTrue(service.status.value.extensionWants)
        // The extension stops; local consumers still want the default.
        link.demand(CameraDemand(false, 1920, 1080, 24))
        assertEquals(CameraDemand.LOCAL, service.demand.value)

        closeWindow.release()
        closeWindow.release() // idempotent
        viewerA.release()
        assertTrue(service.demand.value.want)
        viewerB.release()
        assertFalse(service.demand.value.want)
        assertEquals(
            listOf("true:1280x720@30", "true:1920x1080@24", "true:1280x720@30", "false:1920x1080@24"),
            demands.drop(1).map { "${it.want}:${it.width}x${it.height}@${it.fps}" },
        )
        assertEquals(false to 0, service.status.value.windowOpen to service.status.value.streamViewers)
    }

    @Test
    fun `unionDemand - the extension wins when it asks, local default otherwise, else unchanged`() {
        val ext = CameraDemand(true, 640, 480, 15)
        assertEquals(ext, unionDemand(ext, 0))
        assertEquals(ext, unionDemand(ext, 3))
        assertEquals(CameraDemand(true, 1280, 720, 30), unionDemand(ext.copy(want = false), 1))
        assertEquals(ext.copy(want = false), unionDemand(ext.copy(want = false), 0))
    }

    @Test
    fun `frames go to the extension only while it asks, and to local consumers while any watch`() {
        val link = connectedLink()
        val clock = FakeClock(0)
        val service = DefaultCameraService(link, clock)
        val local = Collections.synchronizedList(mutableListOf<ByteArray>())
        service.subscribeFrames { local += it }
        service.streamStarted(CameraSource("Pixel 9", CameraFacing.Back))
        val release = service.addLocalConsumer(LocalCameraConsumer.Viewer)
        val a = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)
        assertTrue(service.frame(a))
        assertEquals(0, link.sentFrames.size, "the extension did not ask")
        assertEquals(1, local.size)
        assertSame(a, local[0], "the same array, never re-encoded")
        clock.now = 40
        val latest = service.latestFrame()!!
        assertSame(a, latest.jpeg)
        assertEquals(0, latest.at)
        link.demand(wanted)
        assertTrue(service.frame(a))
        assertEquals(1, link.sentFrames.size)
        release.release()
        service.streamStopped()
        assertNull(service.latestFrame(), "no phone: no latest frame")
    }

    @Test
    fun `a frame no one takes is not delivered (and not counted)`() {
        val link = connectedLink()
        val service = DefaultCameraService(link, FakeClock(0))
        service.streamStarted(CameraSource("Pixel 9", CameraFacing.Back))
        assertFalse(service.frame(jpeg))
        link.demand(wanted)
        link.accepting = false // backed up: dropped by the link
        assertFalse(service.frame(jpeg))
    }

    @Test
    fun `shows the stream URL in the status`() {
        val service = DefaultCameraService(connectedLink(), FakeClock())
        val statuses = record(service.status)
        service.setStreamUrl("http://127.0.0.1:7720/webcam")
        service.setStreamUrl("http://127.0.0.1:7720/webcam")
        assertEquals("http://127.0.0.1:7720/webcam", service.status.value.streamUrl)
        assertEquals(1, statuses.size - 1)
    }

    @Test
    fun `close() closes the link and stops following it`() {
        val link = connectedLink()
        val service = DefaultCameraService(link, FakeClock())
        service.close()
        assertTrue(link.closed)
        link.connect()
        link.demand(wanted)
        assertFalse(service.demand.value.want, "a closed service no longer follows the link")
    }

    @Test
    fun `frames, consumers and link changes from many threads leave a consistent state`() {
        val link = connectedLink()
        val service = DefaultCameraService(link)
        service.streamStarted(CameraSource("Pixel 9", CameraFacing.Back))
        val pool = Executors.newFixedThreadPool(4)
        val done = CountDownLatch(4)
        repeat(2) {
            pool.execute {
                repeat(500) { service.addLocalConsumer(LocalCameraConsumer.Viewer).release() }
                done.countDown()
            }
        }
        pool.execute {
            repeat(500) { service.frame(jpeg) }
            done.countDown()
        }
        pool.execute {
            repeat(200) { link.demand(if (it % 2 == 0) wanted else CameraDemand.NONE) }
            done.countDown()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(0, service.status.value.streamViewers)
        assertEquals(CameraDemand.NONE, service.demand.value)
    }
}
