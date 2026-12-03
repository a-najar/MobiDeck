package dev.youdroid.mobideck.domain.remote

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InputPacerTest {

    @Test
    fun `under the budget everything goes out at once`() {
        val pacer = InputPacer<Int>(maxPerWindow = 3, windowMs = 1_000)
        assertEquals(listOf(1), pacer.offer(1, nowMs = 0))
        assertEquals(listOf(2), pacer.offer(2, nowMs = 10))
        assertNull(pacer.msUntilNext(10))
    }

    @Test
    fun `a burst over the budget is queued in order and released as the window slides - nothing lost`() {
        val pacer = InputPacer<Int>(maxPerWindow = 25, windowMs = 1_000)
        // An autocorrect edit: 32 Backspaces + the new word, all at once.
        val sentNow = (1..33).flatMap { pacer.offer(it, nowMs = 0) }
        assertEquals((1..25).toList(), sentNow)
        assertEquals(8, pacer.queued)
        assertEquals(500L, pacer.msUntilNext(500))
        assertEquals(emptyList<Int>(), pacer.release(999))
        // Then evenly, one per 1000 / 25 = 40 ms: never a second burst.
        assertEquals(listOf(26), pacer.release(1_000))
        assertEquals(40L, pacer.msUntilNext(1_000))
        assertEquals(emptyList<Int>(), pacer.release(1_039))
        assertEquals(listOf(27), pacer.release(1_040))
        val rest = (2..7).flatMap { pacer.release(1_000L + 40 * it) }
        assertEquals((28..33).toList(), rest)
        assertNull(pacer.msUntilNext(1_280))
    }

    @Test
    fun `a backlog survives the desktop seeing the first burst late - its window never overflows`() {
        // The desktop's limiter (30 per 1000 ms, by arrival) when the first 25 arrive 150 ms late and
        // everything after on time: a second burst at +1000 would have lost 15 of 20. Spaced at 40 ms,
        // the 5 messages of headroom cover up to 5 × 40 = 200 ms of such lag.
        val pacer = InputPacer<Int>(maxPerWindow = 25, windowMs = 1_000)
        val arrivals = mutableListOf<Long>()
        var now = 0L
        (1..45).forEach { item -> pacer.offer(item, now).forEach { arrivals += now + 150 } }
        while (pacer.queued > 0) {
            now += pacer.msUntilNext(now) ?: 0L
            pacer.release(now).forEach { arrivals += now }
        }
        assertEquals(45, arrivals.size)
        val accepted = ArrayDeque<Long>()
        var dropped = 0
        for (t in arrivals.sorted()) {
            while (accepted.isNotEmpty() && accepted.first() <= t - 1_000) accepted.removeFirst()
            if (accepted.size >= 30) dropped++ else accepted.addLast(t)
        }
        assertEquals(0, dropped)
    }

    @Test
    fun `once the backlog is gone a new burst under the budget goes out at once again`() {
        val pacer = InputPacer<Int>(maxPerWindow = 2, windowMs = 1_000)
        (1..3).forEach { pacer.offer(it, 0) }
        assertEquals(listOf(3), pacer.release(1_000))
        assertNull(pacer.msUntilNext(1_000))
        assertEquals(listOf(4), pacer.offer(4, 2_500))
        assertEquals(listOf(5), pacer.offer(5, 2_500))
    }

    @Test
    fun `no sliding window of the desktop's size ever sees more than the budget`() {
        val pacer = InputPacer<Int>(maxPerWindow = 25, windowMs = 1_000)
        val sendTimes = mutableListOf<Long>()
        var now = 0L
        (1..100).forEach { item -> pacer.offer(item, now).forEach { _ -> sendTimes += now } }
        while (pacer.queued > 0) {
            now += pacer.msUntilNext(now) ?: 0L
            pacer.release(now).forEach { _ -> sendTimes += now }
        }
        assertEquals(100, sendTimes.size)
        for (t in sendTimes) assertEquals(true, sendTimes.count { it in t until t + 1_000 } <= 25)
    }

    @Test
    fun `adjacent queued items merge - already sent ones never do`() {
        val pacer = InputPacer<String>(maxPerWindow = 1, windowMs = 1_000, merge = { a, b -> (a + b).takeIf { it.length <= 4 } })
        assertEquals(listOf("a"), pacer.offer("a", 0))
        assertEquals(emptyList<String>(), pacer.offer("b", 0))
        assertEquals(emptyList<String>(), pacer.offer("cd", 0)) // queued "bcd"
        assertEquals(emptyList<String>(), pacer.offer("ef", 0)) // "bcdef" is too long: its own item
        assertEquals(listOf("bcd"), pacer.release(1_000))
        assertEquals(listOf("ef"), pacer.release(2_000))
    }

    @Test
    fun `the backlog is bounded and clear forgets everything`() {
        val pacer = InputPacer<Int>(maxPerWindow = 1, windowMs = 1_000, maxQueued = 2)
        (1..5).forEach { pacer.offer(it, 0) }
        assertEquals(2, pacer.queued)
        pacer.clear()
        assertEquals(0, pacer.queued)
        assertEquals(listOf(9), pacer.offer(9, 0))
    }
}
