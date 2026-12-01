package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerAccelerationTest {

    @Test
    fun `slow moves are precise, fast moves are amplified up to the cap`() {
        assertEquals(PointerAcceleration.MIN_GAIN, PointerAcceleration.gain(0f), 0f)
        assertEquals(PointerAcceleration.MIN_GAIN, PointerAcceleration.gain(PointerAcceleration.SLOW_DP_PER_MS), 0f)
        assertEquals(PointerAcceleration.MAX_GAIN, PointerAcceleration.gain(PointerAcceleration.FAST_DP_PER_MS), 0f)
        assertEquals(PointerAcceleration.MAX_GAIN, PointerAcceleration.gain(100f), 0f)
        assertEquals(PointerAcceleration.MIN_GAIN, PointerAcceleration.gain(Float.NaN), 0f)
    }

    @Test
    fun `gain never decreases as the finger speeds up, and is continuous`() {
        var previous = PointerAcceleration.gain(0f)
        var speed = 0f
        while (speed <= 2f) {
            val g = PointerAcceleration.gain(speed)
            assertTrue("gain($speed)=$g < $previous", g >= previous)
            assertTrue("jump at $speed", g - previous < 0.05f)
            previous = g
            speed += 0.001f
        }
    }

    @Test
    fun `pointer delta keeps direction and scales by base times gain`() {
        val (dx, dy) = PointerAcceleration.pointerDelta(1f, -1f, 100)
        assertEquals(PointerAcceleration.BASE_PX_PER_DP, dx, 1e-4f)
        assertEquals(-PointerAcceleration.BASE_PX_PER_DP, dy, 1e-4f)
        val (fx, _) = PointerAcceleration.pointerDelta(40f, 0f, 8)
        assertEquals(40f * PointerAcceleration.BASE_PX_PER_DP * PointerAcceleration.MAX_GAIN, fx, 1e-3f)
    }

    @Test
    fun `same timestamps and bad numbers are handled`() {
        val (dx, _) = PointerAcceleration.pointerDelta(2f, 0f, 0)
        assertTrue(dx > 0f)
        assertEquals(0f to 0f, PointerAcceleration.pointerDelta(Float.NaN, 1f, 10))
        assertEquals(0f to 0f, PointerAcceleration.scrollDelta(1f, Float.POSITIVE_INFINITY))
    }

    @Test
    fun `scroll is natural - fingers up scroll towards the end of the document`() {
        val (dx, dy) = PointerAcceleration.scrollDelta(0f, -10f)
        assertEquals(0f, dx, 0f)
        assertEquals(10f * PointerAcceleration.SCROLL_PX_PER_DP, dy, 0f)
    }
}

class MotionCoalescerTest {

    @Test
    fun `the first move goes out at once, later ones are summed until the interval passes`() {
        val c = MotionCoalescer(intervalMs = 17)
        assertEquals(listOf(Motion(MotionKind.Pointer, 1f, 2f)), c.offer(MotionKind.Pointer, 1f, 2f, 1000))
        assertTrue(c.offer(MotionKind.Pointer, 3f, 0f, 1005).isEmpty())
        assertTrue(c.offer(MotionKind.Pointer, 1f, -1f, 1010).isEmpty())
        assertEquals(7L, c.msUntilDue(1010))
        assertEquals(listOf(Motion(MotionKind.Pointer, 5f, -1f)), c.offer(MotionKind.Pointer, 1f, 0f, 1017))
    }

    @Test
    fun `never more than 60 sends per second however fast moves arrive`() {
        val c = MotionCoalescer()
        var sends = 0
        var sum = 0f
        for (t in 0L until 1000L) {
            val out = c.offer(MotionKind.Pointer, 1f, 0f, t)
            sends += out.size
            sum += out.sumOf { it.dx.toDouble() }.toFloat()
        }
        sum += c.drain(1000).sumOf { it.dx.toDouble() }.toFloat()
        assertTrue("sends=$sends", sends <= RemoteInputRules.MAX_MOTION_MESSAGES_PER_SECOND)
        assertEquals("no motion lost", 1000f, sum, 0f)
        assertEquals(17L, MotionCoalescer.INTERVAL_MS)
    }

    @Test
    fun `pointer and scroll are kept apart and drain flushes both`() {
        val c = MotionCoalescer(intervalMs = 17)
        c.offer(MotionKind.Pointer, 1f, 1f, 0)
        c.offer(MotionKind.Scroll, 0f, 5f, 1)
        c.offer(MotionKind.Pointer, 2f, 0f, 2)
        assertTrue(c.hasPending)
        assertEquals(listOf(Motion(MotionKind.Pointer, 2f, 0f), Motion(MotionKind.Scroll, 0f, 5f)), c.drain(3))
        assertFalse(c.hasPending)
        assertTrue(c.drain(4).isEmpty())
    }

    @Test
    fun `moves that cancel out send nothing and clear resets the clock`() {
        val c = MotionCoalescer(intervalMs = 17)
        c.offer(MotionKind.Pointer, 1f, 0f, 0)
        c.offer(MotionKind.Pointer, 1f, 0f, 1)
        c.offer(MotionKind.Pointer, -1f, 0f, 2)
        assertTrue(c.drain(3).isEmpty())
        c.clear()
        assertEquals(0L, c.msUntilDue(4))
    }
}

class TrackpadGestureRecognizerTest {

    private val r = TrackpadGestureRecognizer()
    private val slop = TrackpadGestureRecognizer.TOUCH_SLOP_DP

    @Test
    fun `quick tap is a left click`() {
        r.down(1, 10f, 10f, 0)
        r.move(1, 11f, 10f, 50) // within slop
        assertEquals(listOf(TrackpadAction.Click(PointerButton.Left, ClickState.Click)), r.up(1, 11f, 10f, 120))
    }

    @Test
    fun `a slow still touch is not a click`() {
        r.down(1, 10f, 10f, 0)
        assertTrue(r.up(1, 10f, 10f, TrackpadGestureRecognizer.TAP_MAX_MS + 1).isEmpty())
    }

    @Test
    fun `one finger moves the pointer once past the slop, with deltas and time`() {
        r.down(1, 0f, 0f, 0)
        assertTrue(r.move(1, 3f, 0f, 10).isEmpty())
        assertEquals(listOf(TrackpadAction.Move(slop + 2f, 0f, 20)), r.move(1, slop + 2f, 0f, 20))
        assertEquals(listOf(TrackpadAction.Move(5f, -1f, 10)), r.move(1, slop + 7f, -1f, 30))
        assertTrue("a moved touch never clicks", r.up(1, slop + 7f, -1f, 40).isEmpty())
    }

    @Test
    fun `press and hold, then drag - down, moves, up`() {
        r.down(1, 0f, 0f, 0)
        assertEquals(TrackpadGestureRecognizer.HOLD_MS, r.holdDeadline)
        assertTrue("too early", r.holdElapsed(100).isEmpty())
        assertEquals(listOf(TrackpadAction.Click(PointerButton.Left, ClickState.Down)), r.holdElapsed(TrackpadGestureRecognizer.HOLD_MS))
        assertTrue(r.isDragging)
        assertNull(r.holdDeadline)
        assertEquals(listOf(TrackpadAction.Move(2f, 0f, 500)), r.move(1, 2f, 0f, 500))
        assertEquals(
            listOf(TrackpadAction.Move(1f, 1f, 100), TrackpadAction.Click(PointerButton.Left, ClickState.Up)),
            r.up(1, 3f, 1f, 600),
        )
        assertFalse(r.isDragging)
    }

    @Test
    fun `moving before the hold time cancels the hold`() {
        r.down(1, 0f, 0f, 0)
        r.move(1, slop + 1f, 0f, 50)
        assertNull(r.holdDeadline)
        assertTrue(r.holdElapsed(1000).isEmpty())
    }

    @Test
    fun `two-finger tap is a right click`() {
        r.down(1, 10f, 10f, 0)
        r.down(2, 40f, 10f, 20)
        assertEquals(listOf(TrackpadAction.Click(PointerButton.Right, ClickState.Click)), r.up(1, 10f, 10f, 150))
        assertTrue("the last finger lifting does nothing", r.up(2, 40f, 10f, 160).isEmpty())
    }

    @Test
    fun `two fingers moving scroll by the centroid and never click`() {
        r.down(1, 0f, 0f, 0)
        r.down(2, 20f, 0f, 5)
        assertTrue(r.move(1, 0f, -4f, 10).isEmpty()) // centroid moved 2 dp: inside the slop
        assertEquals(listOf(TrackpadAction.Scroll(0f, -10f)), r.move(2, 20f, -16f, 20))
        assertEquals(listOf(TrackpadAction.Scroll(0f, -2f)), r.move(1, 0f, -8f, 30))
        assertTrue(r.up(1, 0f, -8f, 40).isEmpty())
        assertTrue("a lone finger after scrolling doesn't move the pointer", r.move(2, 50f, 50f, 50).isEmpty())
        assertTrue(r.up(2, 50f, 50f, 60).isEmpty())
        // and the next gesture starts clean
        r.down(3, 0f, 0f, 100)
        assertEquals(listOf(TrackpadAction.Click(PointerButton.Left, ClickState.Click)), r.up(3, 0f, 0f, 150))
    }

    @Test
    fun `a slow two-finger touch is not a right click`() {
        r.down(1, 0f, 0f, 0)
        r.down(2, 10f, 0f, 0)
        assertTrue(r.up(1, 0f, 0f, TrackpadGestureRecognizer.TWO_FINGER_TAP_MAX_MS + 1).isEmpty())
    }

    @Test
    fun `extra fingers during a drag are ignored and cancel releases the button`() {
        r.down(1, 0f, 0f, 0)
        r.holdElapsed(TrackpadGestureRecognizer.HOLD_MS)
        r.down(2, 50f, 50f, 600)
        assertTrue(r.isDragging)
        assertEquals(listOf(TrackpadAction.Click(PointerButton.Left, ClickState.Up)), r.cancel())
        assertTrue(r.cancel().isEmpty())
    }
}

class RemoteTypingTest {

    private val s = RemoteTyping.SENTINEL

    @Test
    fun `typing appends text`() {
        val r = RemoteTyping.diff(s, "${s}h")
        assertEquals(TypingEdit(0, "h"), r.edit)
        assertFalse(r.resetField)
    }

    @Test
    fun `backspace on an empty field still deletes, and the sentinel comes back`() {
        val r = RemoteTyping.diff(s, s.dropLast(1))
        assertEquals(TypingEdit(1, ""), r.edit)
        assertTrue(r.resetField)
    }

    @Test
    fun `autocorrect replays as backspaces plus the new word`() {
        val r = RemoteTyping.diff("${s}teh", "${s}the ")
        assertEquals(TypingEdit(2, "he "), r.edit)
    }

    @Test
    fun `emoji count as one backspace and are never split`() {
        assertEquals(TypingEdit(1, ""), RemoteTyping.diff("${s}a👍", "${s}a").edit)
        // thumbs up -> thumbs down share the high surrogate; the whole emoji is replaced.
        assertEquals(TypingEdit(1, "👎"), RemoteTyping.diff("${s}👍", "${s}👎").edit)
    }

    @Test
    fun `newline is typed and resets the field, control characters are dropped`() {
        val r = RemoteTyping.diff(s, "${s}ok\n")
        assertEquals(TypingEdit(0, "ok\n"), r.edit)
        assertTrue(r.resetField)
        assertEquals(TypingEdit(0, "ab"), RemoteTyping.diff(s, "${s}a\u0007b").edit)
    }

    @Test
    fun `a long buffer resets, and huge deletions are capped`() {
        val long = s + "x".repeat(RemoteTyping.MAX_BUFFER)
        assertTrue(RemoteTyping.diff(s + "x".repeat(RemoteTyping.MAX_BUFFER - 1), long).resetField)
        assertEquals(RemoteTyping.MAX_BACKSPACES, RemoteTyping.diff(long, s).edit.backspaces)
    }

    @Test
    fun `chunks respect the typeText limit and surrogate pairs`() {
        val text = "a".repeat(255) + "👍" + "b"
        val chunks = RemoteTyping.chunks(text)
        assertEquals(listOf("a".repeat(255), "👍b"), chunks)
        assertTrue(chunks.all { RemoteInputRules.isTypeable(it) })
        assertTrue(RemoteTyping.chunks("").isEmpty())
    }

    @Test
    fun `a single letter or digit can become a shortcut key`() {
        assertEquals("c", RemoteTyping.shortcutKey("C"))
        assertEquals("1", RemoteTyping.shortcutKey("1"))
        assertNull(RemoteTyping.shortcutKey("ab"))
        assertNull(RemoteTyping.shortcutKey("é"))
    }
}
