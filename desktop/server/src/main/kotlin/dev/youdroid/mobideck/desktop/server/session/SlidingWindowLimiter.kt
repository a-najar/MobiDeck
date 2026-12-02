package dev.youdroid.mobideck.desktop.server.session

import dev.youdroid.mobideck.desktop.server.Clock

/**
 * At most [limit] accepted events in any [windowMs] span. Rejected events are not recorded, so a
 * client that backs off recovers within one window. Reference: desktop-companion/src/rate-limit.ts.
 */
class SlidingWindowLimiter(private val limit: Int, private val clock: Clock, private val windowMs: Long = 1_000) {
    private val accepted = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock.nowMillis()
        while (accepted.isNotEmpty() && accepted.first() <= now - windowMs) accepted.removeFirst()
        if (accepted.size >= limit) return false
        accepted.addLast(now)
        return true
    }
}
