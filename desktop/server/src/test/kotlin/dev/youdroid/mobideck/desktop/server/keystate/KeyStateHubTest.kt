package dev.youdroid.mobideck.desktop.server.keystate

import dev.youdroid.mobideck.desktop.server.fakes.ManualLiveTimer
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.ServerMessages
import dev.youdroid.mobideck.protocol.WireKeyState
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of desktop-companion/src/keystate/hub.test.ts, plus the normalising rules of protocol.ts. */
class KeyStateHubTest {
    private val timer = ManualLiveTimer(startMillis = 1_000)

    private fun hub(minIntervalMs: Long = 0) = CoalescingKeyStateHub(timer, timer::nowMillis, minIntervalMs)

    private fun update(id: String, label: String? = null, caption: String? = null, on: Boolean? = null, value: Double? = null, badge: Int? = null, image: String? = null, bytes: ByteArray? = null) =
        KeyStateUpdate(WireKeyState(id, on = on, label = label, caption = caption, value = value, badge = badge, image = image), bytes)

    @Test
    fun `replaces each override as a whole, id-only clears`() {
        val hub = hub()
        hub.set(listOf(update("a", label = "A", on = true)))
        hub.set(listOf(update("a", caption = "x")))
        assertEquals(listOf(WireKeyState("a", caption = "x")), hub.snapshot())
        hub.set(listOf(KeyStateUpdate.clear("a")))
        assertEquals(emptyList(), hub.snapshot())
    }

    @Test
    fun `coalesces broadcasts to one per interval, latest value per key wins`() {
        val hub = hub(minIntervalMs = 100)
        val sent = mutableListOf<ServerMessage.KeyState>()
        hub.subscribe { sent += it }
        hub.set(listOf(update("cpu", value = 0.1))) // the first one goes out at once
        hub.set(listOf(update("cpu", value = 0.2)))
        hub.set(listOf(update("cpu", value = 0.3), update("ram", value = 0.5)))
        assertEquals(1, sent.size)
        timer.advanceBy(99)
        assertEquals(1, sent.size)
        timer.advanceBy(1)
        assertEquals(
            listOf(
                ServerMessages.keyState(listOf(WireKeyState("cpu", value = 0.1))),
                ServerMessages.keyState(listOf(WireKeyState("cpu", value = 0.3), WireKeyState("ram", value = 0.5))),
            ),
            sent,
        )
    }

    @Test
    fun `snapshot messages - replace first, filtered to layout keys, chunked at 128`() {
        val hub = hub()
        hub.set(List(130) { i -> update("k$i", badge = i + 1) })
        val all = hub.snapshotMessages()
        assertEquals(2, all.size)
        assertTrue(all[0].replace)
        assertFalse(all[1].replace)
        assertEquals(130, all[0].keys.size + all[1].keys.size)
        assertEquals(listOf(ServerMessages.keyState(listOf(WireKeyState("k1", badge = 2)), replace = true)), hub.snapshotMessages(setOf("k1")))
        hub.clearAll()
        assertEquals(emptyList(), hub.snapshotMessages())
    }

    @Test
    fun `broadcasts are chunked at 128 keys per message too`() {
        val hub = hub()
        val sent = mutableListOf<ServerMessage.KeyState>()
        hub.subscribe { sent += it }
        hub.set(List(300) { i -> update("k$i", badge = i) })
        assertEquals(listOf(128, 128, 44), sent.map { it.keys.size })
        assertTrue(sent.none { it.replace })
    }

    @Test
    fun `serves override images only while an override references them`() {
        val hub = hub()
        val hash = "a".repeat(64)
        hub.set(listOf(update("np", label = "Song", image = hash, bytes = "png".toByteArray())))
        assertContentEquals("png".toByteArray(), hub.imageBytes(hash))
        hub.set(listOf(update("np", label = "Next song")))
        assertNull(hub.imageBytes(hash))
    }

    @Test
    fun `normalises what providers write (long labels, out-of-range values)`() {
        val hub = hub()
        hub.set(listOf(update("k", label = "x".repeat(50), value = -2.0)))
        val state = hub.snapshot().single()
        assertEquals(24, state.label!!.length)
        assertTrue(state.label!!.endsWith("…"))
        assertEquals(0.0, state.value)
    }

    @Test
    fun `normalising drops malformed icons and image hashes and clamps badges`() {
        val state = WireKeyState("k", caption = "c".repeat(24), icon = "Not An Icon", image = "short", value = Double.NaN, badge = 1_000_000).normalised()
        assertEquals(WireKeyState("k", caption = "c".repeat(24), badge = MAX_KEY_STATE_BADGE), state)
        assertEquals(WireKeyState("k", value = 1.0, badge = 0, icon = "mic-off"), WireKeyState("k", value = 7.0, badge = -3, icon = "mic-off").normalised())
    }

    @Test
    fun `clearAll tells phones about every key it clears, close stops broadcasts`() {
        val hub = hub(minIntervalMs = 100)
        val sent = mutableListOf<ServerMessage.KeyState>()
        hub.subscribe { sent += it }
        hub.set(listOf(update("a", caption = "1"), update("b", caption = "2")))
        hub.clearAll()
        timer.advanceBy(100)
        assertEquals(ServerMessages.keyState(listOf(WireKeyState("a"), WireKeyState("b"))), sent.last())
        hub.set(listOf(update("c", caption = "3")))
        hub.close()
        timer.advanceBy(1_000)
        assertEquals(2, sent.size, "nothing after close")
    }

    @Test
    fun `an unsubscribed listener hears nothing more`() {
        val hub = hub()
        val sent = mutableListOf<ServerMessage.KeyState>()
        val subscription = hub.subscribe { sent += it }
        hub.set(listOf(update("a", caption = "1")))
        subscription.close()
        hub.set(listOf(update("a", caption = "2")))
        assertEquals(1, sent.size)
    }
}
