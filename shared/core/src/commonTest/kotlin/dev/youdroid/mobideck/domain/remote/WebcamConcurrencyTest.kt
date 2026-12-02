package dev.youdroid.mobideck.domain.remote

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * The frame pacer and meter are shared between the camera's thread (Android analyzer, iOS video
 * queue) and the UI. Their locks must be real on every target — on Kotlin/Native too (kmp-fixes F15):
 * an unguarded ArrayDeque loses entries or throws under this load.
 */
class WebcamConcurrencyTest {

    @Test
    fun `the meter counts every frame recorded from many threads at once`() = runTest {
        val meter = FrameRateMeter()
        hammer { repeat(PER_WORKER) { meter.record(nowMs = 0) } }
        assertEquals(WORKERS * PER_WORKER, meter.framesPerSecond(nowMs = 0))
    }

    @Test
    fun `the meter trims and resets safely while other threads record`() = runTest {
        val meter = FrameRateMeter()
        hammer { worker ->
            repeat(PER_WORKER) { i ->
                val now = i.toLong()
                if (worker == 0 && i % 100 == 0) meter.reset() else meter.record(now)
                meter.framesPerSecond(now)
            }
        }
        // Every frame recorded after the last reset is within the window at the last timestamp.
        assertTrue(meter.framesPerSecond(nowMs = PER_WORKER - 1L) in 0..WORKERS * PER_WORKER)
        meter.reset()
        assertEquals(0, meter.framesPerSecond(nowMs = PER_WORKER - 1L))
    }

    @Test
    fun `the pacer keeps every send recorded from many threads`() = runTest {
        val pacer = CameraFramePacer(maxFps = WebcamRules.MAX_FPS)
        hammer { repeat(PER_WORKER) { pacer.markSent(nowMs = 0) } }
        assertFalse(pacer.isDue(nowMs = 0)) // thousands sent in this window
        assertTrue(pacer.isDue(nowMs = 1_050)) // all of them have left the window
    }

    @Test
    fun `the pacer stays consistent when checks and sends interleave across threads`() = runTest {
        val pacer = CameraFramePacer(maxFps = WebcamRules.MAX_FPS)
        hammer {
            repeat(PER_WORKER) { i ->
                val now = i.toLong()
                if (pacer.isDue(now)) pacer.markSent(now)
            }
        }
        // Long after the last send nothing is left in the window, whatever the interleaving was.
        assertTrue(pacer.isDue(nowMs = PER_WORKER + 1_050L))
    }

    private suspend fun hammer(work: (worker: Int) -> Unit) = withContext(Dispatchers.Default) {
        repeat(WORKERS) { worker -> launch { work(worker) } }
    }

    private companion object {
        const val WORKERS = 8
        const val PER_WORKER = 2_000
    }
}
