package dev.youdroid.mobideck.desktop.app.webcam

import dev.youdroid.mobideck.desktop.server.fakes.FakeWebcamApi
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WebcamFramesTest {
    private fun jpeg(tag: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), tag.toByte())

    @Test
    fun `decodes each frame while active and forgets it on stop`() = runTest {
        val api = FakeWebcamApi()
        val decoder = StandardTestDispatcher(testScheduler)
        val frames = WebcamFrames(api, backgroundScope, decode = { "frame ${it[2]}" }, decodeContext = decoder)
        frames.start()
        api.emit(jpeg(1))
        testScheduler.runCurrent()
        assertEquals("frame 1", frames.frame.value)
        api.emit(jpeg(2))
        testScheduler.runCurrent()
        assertEquals("frame 2", frames.frame.value)

        frames.stop()
        assertNull(frames.frame.value)
        assertFalse(frames.active)
        api.emit(jpeg(3))
        testScheduler.runCurrent()
        assertNull(frames.frame.value, "no subscription after stop")
    }

    @Test
    fun `frames arriving before the decoder runs are skipped - only the newest is decoded`() = runTest {
        val api = FakeWebcamApi()
        val decoded = mutableListOf<Int>()
        val frames = WebcamFrames(api, backgroundScope, decode = { decoded += it[2].toInt(); it[2].toInt() }, decodeContext = StandardTestDispatcher(testScheduler))
        frames.start()
        repeat(5) { api.emit(jpeg(it)) }
        testScheduler.runCurrent()
        assertEquals(listOf(4), decoded)
        assertEquals(4, frames.frame.value)
    }

    @Test
    fun `a frame arriving during a slow decode waits, frames in between are dropped`() {
        val api = FakeWebcamApi()
        val executor = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val done = CountDownLatch(2)
        val decoded = java.util.Collections.synchronizedList(mutableListOf<Int>())
        try {
            val frames = WebcamFrames(api, scope, decode = { bytes ->
                val tag = bytes[2].toInt()
                if (tag == 0) {
                    firstStarted.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                }
                decoded += tag
                done.countDown()
                tag
            })
            frames.start()
            api.emit(jpeg(0))
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            // The decoder is busy: these replace each other and never block the caller (the session thread).
            (1..9).forEach { api.emit(jpeg(it)) }
            releaseFirst.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(listOf(0, 9), decoded.toList())
            frames.stop()
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun `a window opened mid-stream shows the latest frame at once`() = runTest {
        val api = FakeWebcamApi().apply { emit(jpeg(7)) }
        val frames = WebcamFrames(api, backgroundScope, decode = { it[2].toInt() }, decodeContext = StandardTestDispatcher(testScheduler))
        frames.start()
        testScheduler.runCurrent()
        assertEquals(7, frames.frame.value)
    }

    @Test
    fun `an undecodable frame is skipped and the previous one stays`() = runTest {
        val api = FakeWebcamApi()
        val frames = WebcamFrames(api, backgroundScope, decode = { if (it[2].toInt() == 2) error("corrupt") else it[2].toInt() }, decodeContext = StandardTestDispatcher(testScheduler))
        frames.start()
        api.emit(jpeg(1))
        testScheduler.runCurrent()
        api.emit(jpeg(2))
        testScheduler.runCurrent()
        assertEquals(1, frames.frame.value)
    }

    @Test
    fun `start is idempotent - one subscription`() = runTest {
        val api = FakeWebcamApi()
        var decodes = 0
        val frames = WebcamFrames(api, backgroundScope, decode = { decodes++; it }, decodeContext = StandardTestDispatcher(testScheduler))
        frames.start()
        frames.start()
        api.emit(jpeg(1))
        testScheduler.runCurrent()
        assertEquals(1, decodes)
        frames.stop()
        frames.stop()
    }

    @Test
    fun `clear forgets the frame but keeps decoding`() = runTest {
        val api = FakeWebcamApi()
        val frames = WebcamFrames(api, backgroundScope, decode = { it[2].toInt() }, decodeContext = StandardTestDispatcher(testScheduler))
        frames.start()
        api.emit(jpeg(1))
        testScheduler.runCurrent()
        frames.clear()
        assertNull(frames.frame.value)
        api.emit(jpeg(2))
        testScheduler.runCurrent()
        assertEquals(2, frames.frame.value)
    }

    @Test
    fun `the Skia decoder reads a real JPEG and refuses garbage`() {
        val image = assertNotNull(decodeJpeg(TestJpegs.card(64, 36)))
        assertEquals(64 to 36, image.width to image.height)
        assertNull(decodeJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)))
    }
}
