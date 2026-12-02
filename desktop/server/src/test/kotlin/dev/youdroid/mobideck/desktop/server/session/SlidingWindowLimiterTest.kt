package dev.youdroid.mobideck.desktop.server.session

import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ports rate-limit.test.ts. */
class SlidingWindowLimiterTest {
    @Test
    fun `allows 20 per second and refills as the window slides`() {
        val clock = FakeClock(0)
        val limiter = SlidingWindowLimiter(20, clock)
        repeat(20) { assertTrue(limiter.tryAcquire()) }
        assertFalse(limiter.tryAcquire())
        clock.now = 999
        assertFalse(limiter.tryAcquire())
        clock.now = 1000
        assertTrue(limiter.tryAcquire())
    }

    @Test
    fun `rejected events are not recorded`() {
        val clock = FakeClock(0)
        val limiter = SlidingWindowLimiter(1, clock)
        assertTrue(limiter.tryAcquire())
        clock.now = 500
        assertFalse(limiter.tryAcquire())
        clock.now = 1000
        assertTrue(limiter.tryAcquire(), "the rejected attempt at 500 does not extend the window")
    }
}
