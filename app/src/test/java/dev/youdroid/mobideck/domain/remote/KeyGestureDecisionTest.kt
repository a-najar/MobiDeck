package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PROTOCOL.md v1.4 "Gestures": the client timing rules, driven like the key grid drives them. */
class KeyGestureDecisionTest {

    private val tapOnly = emptySet<KeyGesture>()
    private val hold = setOf(KeyGesture.Hold)
    private val double = setOf(KeyGesture.Double)
    private val both = setOf(KeyGesture.Hold, KeyGesture.Double)

    /**
     * Feeds [inputs] in order, delivering a Tick at every deadline that falls before the next
     * input (as the UI's timeout does), then any deadlines left after the last input.
     * Returns every fired gesture with the time it fired.
     */
    private fun run(supported: Set<KeyGesture>, vararg inputs: GestureInput): List<Pair<KeyGesture, Long>> {
        var state: KeyGestureState = KeyGestureState.Idle
        val fired = mutableListOf<Pair<KeyGesture, Long>>()
        fun step(input: GestureInput) {
            val next = state.on(input, supported)
            state = next.state
            next.fired.forEach { fired += it to input.atMs }
        }
        for (input in inputs) {
            while (true) {
                val deadline = state.deadline(supported) ?: break
                if (deadline > input.atMs) break
                step(GestureInput.Tick(deadline))
            }
            step(input)
        }
        while (true) step(GestureInput.Tick(state.deadline(supported) ?: break))
        assertEquals("ends idle", KeyGestureState.Idle, state)
        return fired
    }

    private fun down(at: Long) = GestureInput.Down(at)
    private fun up(at: Long) = GestureInput.Up(at)
    private fun cancel(at: Long) = GestureInput.Cancel(at)

    @Test
    fun `a key without gestures taps on release, with no added latency, however long it is held`() {
        assertEquals(listOf(KeyGesture.Tap to 80L), run(tapOnly, down(0), up(80)))
        assertEquals(listOf(KeyGesture.Tap to 2_000L), run(tapOnly, down(0), up(2_000)))
        assertNull(KeyGestureState.Pressed(0).deadline(tapOnly))
    }

    @Test
    fun `hold fires at 500 ms while the finger is still down, and the release sends nothing`() {
        assertEquals(listOf(KeyGesture.Hold to 500L), run(hold, down(0), up(1_200)))
        assertEquals(500L, KeyGestureState.Pressed(0).deadline(hold))
    }

    @Test
    fun `a short press on a hold key is a tap on release`() {
        assertEquals(listOf(KeyGesture.Tap to 499L), run(hold, down(0), up(499)))
    }

    @Test
    fun `a release that arrives after the hold time but before the tick is still a hold`() {
        val step = KeyGestureState.Pressed(0).on(up(650), hold)
        assertEquals(listOf(KeyGesture.Hold), step.fired)
        assertEquals(KeyGestureState.Idle, step.state)
    }

    @Test
    fun `only keys with double wait for a second tap - the tap then fires 300 ms after release`() {
        assertEquals(listOf(KeyGesture.Tap to 400L), run(double, down(0), up(100)))
        assertEquals(400L, KeyGestureState.AwaitingSecondTap(100).deadline(double))
        // Same press on a hold-only key: no wait at all.
        assertEquals(listOf(KeyGesture.Tap to 100L), run(hold, down(0), up(100)))
    }

    @Test
    fun `a second press within 300 ms is a double, fired on that press, and its release sends nothing`() {
        assertEquals(listOf(KeyGesture.Double to 350L), run(double, down(0), up(100), down(350), up(420)))
    }

    @Test
    fun `a second press after the window is a tap followed by a new press`() {
        assertEquals(
            listOf(KeyGesture.Tap to 400L, KeyGesture.Tap to 820L),
            run(double, down(0), up(100), down(450), up(520), down(9_000), up(9_010)).take(2),
        )
    }

    @Test
    fun `a late second press whose tick was not delivered still settles the first tap`() {
        val step = KeyGestureState.AwaitingSecondTap(100).on(down(401), double)
        assertEquals(listOf(KeyGesture.Tap), step.fired)
        assertEquals(KeyGestureState.Pressed(401), step.state)
    }

    @Test
    fun `hold and double together - hold wins while down, double on a quick second tap`() {
        assertEquals(listOf(KeyGesture.Hold to 500L), run(both, down(0), up(900)))
        assertEquals(listOf(KeyGesture.Double to 250L), run(both, down(0), up(90), down(250), up(300)))
        assertEquals(listOf(KeyGesture.Tap to 390L), run(both, down(0), up(90)))
        // First tap, then a second press held long: the double already fired on the press.
        assertEquals(listOf(KeyGesture.Double to 200L), run(both, down(0), up(90), down(200), up(1_500)))
    }

    @Test
    fun `a cancelled press (slid off or the page swipe took over) sends nothing`() {
        assertTrue(run(both, down(0), cancel(120)).isEmpty())
        assertTrue(run(tapOnly, down(0), cancel(10)).isEmpty())
        // Cancelling the second press of a double that already fired changes nothing.
        assertEquals(listOf(KeyGesture.Double to 200L), run(double, down(0), up(90), down(200), cancel(260)))
    }

    @Test
    fun `extra fingers while one is down are ignored`() {
        val pressed = KeyGestureState.Pressed(0)
        assertEquals(GestureStep(pressed), pressed.on(down(30), hold))
        assertEquals(GestureStep(KeyGestureState.Consumed), KeyGestureState.Consumed.on(down(30), hold))
    }

    @Test
    fun `ticks before a deadline change nothing`() {
        assertEquals(GestureStep(KeyGestureState.Pressed(0)), KeyGestureState.Pressed(0).on(GestureInput.Tick(499), hold))
        assertEquals(GestureStep(KeyGestureState.AwaitingSecondTap(0)), KeyGestureState.AwaitingSecondTap(0).on(GestureInput.Tick(299), double))
        assertEquals(GestureStep(KeyGestureState.Idle), KeyGestureState.Idle.on(GestureInput.Tick(5), both))
    }

    @Test
    fun `active gestures need the server feature and a non-navigation key`() {
        val key = RemoteKey("k", 0, "K", null, null, null, gestures = setOf(KeyGesture.Hold, KeyGesture.Double))
        assertEquals(both, key.activeGestures(setOf(ServerFeatures.GESTURES)))
        assertTrue(key.activeGestures(emptySet()).isEmpty())
        assertTrue(key.activeGestures(setOf(ServerFeatures.PROFILES)).isEmpty())
        assertTrue(key.copy(folderPageId = "f").activeGestures(setOf(ServerFeatures.GESTURES)).isEmpty())
        assertTrue(key.copy(isBack = true).activeGestures(setOf(ServerFeatures.GESTURES)).isEmpty())
        assertTrue(key.copy(gestures = emptySet()).activeGestures(setOf(ServerFeatures.GESTURES)).isEmpty())
        assertEquals(hold, key.copy(gestures = setOf(KeyGesture.Tap, KeyGesture.Hold)).activeGestures(setOf(ServerFeatures.GESTURES)))
    }
}
