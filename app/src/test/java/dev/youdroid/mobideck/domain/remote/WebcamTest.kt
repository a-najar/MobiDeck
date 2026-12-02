package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebcamTest {

    private val wanted = CameraDemand(want = true, width = 1280, height = 720, fps = 30)

    @Test
    fun `phase follows availability, permission, pause and demand in that order`() {
        assertEquals(WebcamPhase.Unavailable, webcamPhase(available = false, permissionGranted = true, paused = false, demand = wanted))
        assertEquals(WebcamPhase.NeedsPermission, webcamPhase(available = true, permissionGranted = false, paused = false, demand = wanted))
        assertEquals(WebcamPhase.Paused, webcamPhase(available = true, permissionGranted = true, paused = true, demand = wanted))
        assertEquals(WebcamPhase.Waiting, webcamPhase(available = true, permissionGranted = true, paused = false, demand = CameraDemand.NONE))
        assertEquals(WebcamPhase.Streaming(wanted), webcamPhase(available = true, permissionGranted = true, paused = false, demand = wanted))
    }

    @Test
    fun `frames are rotated upright and scaled down to fit the demand, never up`() {
        // A landscape sensor image held in portrait (90°): upright is portrait, fitted into 1280x720.
        assertEquals(FrameSize(405, 720), frameSize(1920, 1080, 90, wanted))
        assertEquals(FrameSize(1280, 720), frameSize(1920, 1080, 0, wanted))
        assertEquals(FrameSize(1280, 720), frameSize(1920, 1080, 180, wanted))
        assertEquals(FrameSize(405, 720), frameSize(1920, 1080, 270, wanted))
        assertEquals(FrameSize(640, 480), frameSize(640, 480, 0, wanted)) // smaller than asked: kept
        assertEquals(FrameSize(960, 720), frameSize(1600, 1200, 0, wanted)) // 4:3 into 16:9 keeps 4:3
    }

    @Test
    fun `only JPEGs up to 1 MiB are sendable`() {
        assertTrue(WebcamRules.isSendable(jpeg(100)))
        assertTrue(WebcamRules.isSendable(jpeg(WebcamRules.MAX_FRAME_BYTES)))
        assertFalse(WebcamRules.isSendable(jpeg(WebcamRules.MAX_FRAME_BYTES + 1)))
        assertFalse(WebcamRules.isSendable(byteArrayOf(0x89.toByte(), 0x50))) // PNG
        assertFalse(WebcamRules.isSendable(byteArrayOf(0xFF.toByte())))
    }

    @Test
    fun `backpressure allows at most two frames in the socket queue`() {
        assertTrue(WebcamRules.canQueue(queuedBytes = 0, frameBytes = 100_000))
        assertTrue(WebcamRules.canQueue(queuedBytes = 100_000, frameBytes = 100_000))
        assertFalse(WebcamRules.canQueue(queuedBytes = 100_001, frameBytes = 100_000))
        assertFalse(WebcamRules.canQueue(queuedBytes = 5_000_000, frameBytes = 100_000))
    }

    @Test
    fun `the pacer keeps any window of a little over a second at the frame limit`() {
        val pacer = CameraFramePacer(maxFps = 30)
        var sent = 0
        // A camera delivering 60 fps for 3 s.
        val sentAt = mutableListOf<Long>()
        for (i in 0 until 180) {
            val now = i * 1000L / 60
            if (pacer.isDue(now)) {
                pacer.markSent(now)
                sentAt += now
                sent++
            }
        }
        assertTrue("sent $sent", sent in 80..90)
        for (start in sentAt) assertTrue(sentAt.count { it in start until start + 1000 } <= 30)
    }

    @Test
    fun `a 30 fps camera is not halved by the pacer`() {
        val pacer = CameraFramePacer(maxFps = 30)
        var sent = 0
        for (i in 0 until 300) {
            val now = i * 1000L / 30
            if (pacer.isDue(now)) {
                pacer.markSent(now)
                sent++
            }
        }
        assertTrue("sent $sent of 300", sent >= 270)
    }

    @Test
    fun `the pacer never allows more than 30 fps even if asked for more`() {
        val pacer = CameraFramePacer(maxFps = 120)
        var sent = 0
        for (now in 0L until 1000L) if (pacer.isDue(now)) {
            pacer.markSent(now)
            sent++
        }
        assertEquals(30, sent)
    }

    @Test
    fun `the meter counts frames of the last second`() {
        val meter = FrameRateMeter()
        for (i in 0 until 30) meter.record(i * 33L)
        assertEquals(30, meter.framesPerSecond(990))
        assertEquals(29, meter.framesPerSecond(1000)) // the frame at t=0 is exactly a second old
        assertEquals(14, meter.framesPerSecond(1500)) // frames at 528..957 ms
        meter.reset()
        assertEquals(0, meter.framesPerSecond(1500))
    }

    @Test
    fun `the gate paces, drops oversize or refused frames, and counts only sent ones`() {
        var now = 0L
        var accept = true
        val sent = mutableListOf<ByteArray>()
        val meter = FrameRateMeter()
        val gate = WebcamFrameGate({ if (accept) sent.add(it) else false }, maxFps = 2, meter = meter, nowMs = { now })
        assertTrue(gate.wantsFrame())
        assertTrue(gate.deliver(jpeg(10)))
        assertFalse(gate.deliver(jpeg(WebcamRules.MAX_FRAME_BYTES + 1)))
        accept = false
        assertFalse(gate.deliver(jpeg(10))) // socket backed up: dropped, not counted
        accept = true
        now = 10
        assertTrue(gate.deliver(jpeg(10)))
        assertFalse(gate.wantsFrame()) // 2 fps reached
        now = 1100
        assertTrue(gate.wantsFrame())
        assertEquals(2, sent.size)
        assertEquals(2, meter.framesPerSecond(500))
    }

    @Test
    fun `flipping swaps the camera`() {
        assertEquals(CameraFacing.Front, CameraFacing.Back.flipped())
        assertEquals(CameraFacing.Back, CameraFacing.Front.flipped())
    }

    private fun jpeg(size: Int) = ByteArray(size).also {
        it[0] = 0xFF.toByte()
        if (size > 1) it[1] = 0xD8.toByte()
    }
}
