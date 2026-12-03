package dev.youdroid.mobideck.desktop.server.pairing

import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.pairing.PairingBackoff.PAUSE_BASE_MS
import dev.youdroid.mobideck.desktop.server.pairing.PairingBackoff.PAUSE_MAX_MS
import dev.youdroid.mobideck.desktop.server.pairing.PairingBackoff.STRIKE_MEMORY_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** D1: the global pause across connections. Ports the backoff cases of pairing.test.ts. */
class PairingBackoffTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val clock = FakeClock(1_767_323_045_006L)
    private var next = 100_000
    private val service = PairingService(InMemoryDeviceStore(), clock, generateCode = { (next++).toString() })

    private fun burnCode(): PairOutcome {
        var last: PairOutcome? = null
        repeat(MAX_FAILED_ATTEMPTS) { last = service.pair(device, "P", "999999") }
        return last!!
    }

    @Test
    fun `doubles the pause after every forced rotation but the first, up to the cap`() {
        assertEquals(0, PairingBackoff.pauseMs(0))
        assertEquals(0, PairingBackoff.pauseMs(1))
        assertEquals(PAUSE_BASE_MS, PairingBackoff.pauseMs(2))
        assertEquals(PAUSE_BASE_MS * 2, PairingBackoff.pauseMs(3))
        assertEquals(PAUSE_BASE_MS * 4, PairingBackoff.pauseMs(4))
        assertEquals(PAUSE_MAX_MS, PairingBackoff.pauseMs(50))
        assertEquals(PAUSE_MAX_MS, PairingBackoff.pauseMs(5000))
    }

    @Test
    fun `one burnt code is free - a person who mistyped five times can pair at once`() {
        assertEquals(PairOutcome.TooManyAttempts, burnCode())
        assertEquals(0, service.pausedForMillis)
        assertIs<PairOutcome.Ok>(service.pair(device, "P", service.code))
    }

    @Test
    fun `after the second burnt code every pair is refused, even with the right code, until the pause ends`() {
        burnCode()
        assertEquals(PairOutcome.TooManyAttempts, burnCode())
        val code = service.code
        assertEquals(PairOutcome.Paused(PAUSE_BASE_MS), service.pair(device, "P", code))
        assertEquals(code, service.code, "a refused attempt neither counts nor rotates")
        clock.now += PAUSE_BASE_MS - 1
        assertEquals(PairOutcome.Paused(1), service.pair(device, "P", "999999"))
        clock.now += 1
        assertEquals(0, service.pausedForMillis)
        assertIs<PairOutcome.Ok>(service.pair(device, "P", code))
    }

    @Test
    fun `the pause grows with every further burnt code`() {
        burnCode()
        burnCode()
        clock.now += PAUSE_BASE_MS
        burnCode()
        assertEquals(PAUSE_BASE_MS * 2, service.pausedForMillis)
        clock.now += PAUSE_BASE_MS * 2
        burnCode()
        assertEquals(PAUSE_BASE_MS * 4, service.pausedForMillis)
    }

    @Test
    fun `a successful pairing clears the count`() {
        burnCode()
        burnCode()
        clock.now += PAUSE_BASE_MS
        assertIs<PairOutcome.Ok>(service.pair(device, "P", service.code))
        burnCode()
        assertEquals(0, service.pausedForMillis)
    }

    @Test
    fun `an hour without a wrong code clears the count`() {
        burnCode()
        clock.now += STRIKE_MEMORY_MS
        burnCode()
        assertEquals(0, service.pausedForMillis)
    }

    @Test
    fun `rotating the code by hand does not lift the pause`() {
        burnCode()
        burnCode()
        service.rotate()
        assertIs<PairOutcome.Paused>(service.pair(device, "P", service.code))
    }

    @Test
    fun `not paused before any attempt (no overflow from the initial deadline)`() {
        assertEquals(0, service.pausedForMillis)
        assertNull(service.pausedUntilMillis.value)
        assertEquals(0, PairingService(InMemoryDeviceStore(), FakeClock(0)).pausedForMillis)
    }

    @Test
    fun `the pause deadline is published while pairing is paused, and cleared by a pairing`() {
        burnCode()
        assertNull(service.pausedUntilMillis.value, "the first burnt code is free")
        burnCode()
        assertEquals(clock.nowMillis() + PAUSE_BASE_MS, service.pausedUntilMillis.value)
        clock.advance(PAUSE_BASE_MS)
        assertIs<PairOutcome.Ok>(service.pair(device, "P", service.code))
        assertNull(service.pausedUntilMillis.value)
    }

    @Test
    fun `New code at the computer lifts the pause and forgets the strikes`() {
        burnCode()
        burnCode()
        burnCode() // a third: longer pause pending
        val before = service.code
        service.startOver()
        assertNotEquals(before, service.code)
        assertEquals(0, service.pausedForMillis)
        assertNull(service.pausedUntilMillis.value)
        assertIs<PairOutcome.Ok>(service.pair(device, "P", service.code))
        // The strikes were forgotten too: one burnt code is free again.
        burnCode()
        assertEquals(0, service.pausedForMillis)
    }
}
