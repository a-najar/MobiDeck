package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.fakes.FakeLiveReaders
import dev.youdroid.mobideck.desktop.server.fakes.ManualLiveTimer
import dev.youdroid.mobideck.desktop.server.keystate.CoalescingKeyStateHub
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.WireKeyState
import java.time.LocalDateTime
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Port of desktop-companion/src/live/service.test.ts. Fakes only: [FakeLiveReaders], a
 * [ManualLiveTimer] and an Unconfined scope, so every tick runs to completion inside the call that
 * starts it and nothing sleeps.
 */
class LiveKeyServiceTest {
    private val timer = ManualLiveTimer()
    private val hub = CoalescingKeyStateHub(timer, timer::nowMillis, minIntervalMs = 0)
    private val messages = mutableListOf<ServerMessage.KeyState>().also { list -> hub.subscribe { list += it } }
    private val ran = mutableListOf<JsonObject>()
    private val readers = FakeLiveReaders()
    private val services = mutableListOf<LiveKeyService>()

    private fun service(
        sources: LiveSources = LiveSources.NONE,
        runAction: (suspend (JsonObject) -> PressOutcome)? = { action -> ran += action; PressOutcome.OK },
    ) = DefaultLiveKeyService(
        hub = hub,
        sources = sources,
        timer = timer,
        scope = CoroutineScope(Dispatchers.Unconfined),
        runAction = runAction,
        now = { LocalDateTime.of(2026, 12, 1, 9, 30, 15) },
    ).also { services += it }

    @AfterTest
    fun closeAll() = services.forEach(LiveKeyService::close)

    private fun profile(vararg keys: String): ProfileConfig {
        val withSlots = keys.mapIndexed { slot, key -> key.trim().removeSuffix("}") + ""","slot":$slot,"label":"k$slot"}""" }
        val text = """{"name":"T","columns":4,"rows":2,"pages":[{"id":"p","name":"P","keys":[${withSlots.joinToString(",")}]}]}"""
        val result = parseConfigText(text)
        check(result is ConfigResult.Ok) { "$result" }
        return result.config
    }

    private fun ProfileConfig.key(id: String): ConfigKey = findKey(id)!!

    private fun snapshot() = hub.snapshot()

    @Test
    fun `runs nothing until a phone (or the window) holds it, and clears its overrides on release`() {
        val service = service(LiveSources(cpuTimes = { CpuTimes(idle = 50.0, total = 100.0) }))
        service.setProfile(profile("""{"id":"cpu","live":{"source":"cpu"}}""", """{"id":"clock","live":{"source":"clock"}}"""))
        assertEquals(0, messages.size)
        assertEquals(0, timer.pending)
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(
            listOf(WireKeyState("cpu", caption = "50%", value = 0.5), WireKeyState("clock", label = "09:30", caption = "Tue 1 Dec")),
            snapshot(),
        )
        service.hold(LiveKeyService.HOLD_WINDOW, true)
        service.hold(LiveKeyService.HOLD_PHONES, false)
        assertEquals(2, snapshot().size, "still held by the window")
        service.hold(LiveKeyService.HOLD_WINDOW, false)
        assertEquals(emptyList(), snapshot())
        assertEquals(0, timer.pending, "no timer left")
    }

    @Test
    fun `refreshes on each key's interval and pushes only changes`() {
        var busy = 0.0
        var total = 0.0
        val service = service(LiveSources(cpuTimes = { total += 100; CpuTimes(idle = total - busy, total = total) }))
        service.setProfile(profile("""{"id":"cpu","live":{"source":"cpu","intervalMs":5000}}"""))
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(listOf(5_000L), timer.pendingDelays)
        val before = messages.size
        timer.advanceBy(5_000) // same load (0 %): nothing new
        assertEquals(before, messages.size)
        busy = 50.0
        timer.advanceBy(5_000)
        assertEquals(listOf(WireKeyState("cpu", caption = "50%", value = 0.5)), snapshot())
    }

    @Test
    fun `a clock wakes on the next minute (or second) and flips on time`() {
        val service = service()
        service.setProfile(profile("""{"id":"clock","live":{"source":"clock"}}""", """{"id":"secs","live":{"source":"clock","seconds":true}}"""))
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(listOf(1_000L, 45_000L), timer.pendingDelays)
        assertEquals(WireKeyState("secs", label = "09:30:15", caption = "Tue 1 Dec"), snapshot().last())
    }

    @Test
    fun `sources without a reader say Not available, a throwing reader does too`() {
        val service = service(LiveSources(battery = { error("boom") }))
        service.setProfile(
            profile(
                """{"id":"mem","live":{"source":"memory"}}""",
                """{"id":"bat","live":{"source":"battery"}}""",
                """{"id":"np","live":{"source":"nowPlaying"}}""",
                """{"id":"cpu","live":{"source":"cpu"}}""",
                """{"id":"mail","live":{"source":"unreadMail"}}""",
            ),
        )
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(List(5) { NOT_AVAILABLE_CAPTION }, snapshot().map { it.caption })
    }

    @Test
    fun `serves now-playing artwork through the hub`() {
        val art = "artwork".toByteArray()
        readers.nowPlaying = NowPlaying(app = "Spotify", playing = true, title = "Song", artist = "Band")
        readers.artwork = art
        val service = service(readers.sources())
        service.setProfile(profile("""{"id":"np","live":{"source":"nowPlaying"}}"""))
        service.hold(LiveKeyService.HOLD_PHONES, true)
        val state = snapshot().single()
        assertEquals("Song", state.label)
        val image = assertNotNull(state.image)
        assertContentEquals(art, hub.imageBytes(image))
        timer.advanceBy(LiveKeyService.DEFAULT_INTERVAL_MS.getValue(LiveSourceId.NowPlaying))
        assertEquals(1, readers.readsOf("artwork"), "same track: the artwork is fetched once")
    }

    @Test
    fun `polls only the readers the profile's keys use`() {
        val service = service(readers.sources())
        service.setProfile(profile("""{"id":"bat","live":{"source":"battery"}}""", """{"id":"plain","action":{"type":"text","text":"x"}}"""))
        service.hold(LiveKeyService.HOLD_PHONES, true)
        timer.advanceBy(60_000)
        assertEquals(3, readers.readsOf("battery"), "at start, 30 s and 60 s")
        listOf("cpu", "memory", "nowPlaying", "unreadMail", "meeting").forEach { assertEquals(0, readers.readsOf(it), it) }
        assertEquals(WireKeyState("bat", caption = "80%", value = 0.8, icon = "battery"), snapshot().single())
    }

    @Test
    fun `a profile change clears keys that are gone and restarts the rest`() {
        val service = service()
        service.setProfile(profile("""{"id":"a","live":{"source":"clock"}}""", """{"id":"b","live":{"source":"clock","format":"12h"}}"""))
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(2, snapshot().size)
        service.setProfile(profile("""{"id":"b","live":{"source":"clock"}}"""))
        assertEquals(listOf(WireKeyState("b", label = "09:30", caption = "Tue 1 Dec")), snapshot())
        service.setProfile(profile("""{"id":"plain","action":{"type":"text","text":"x"}}"""))
        assertEquals(emptyList(), snapshot())
        assertEquals(0, timer.pending)
    }

    @Test
    fun `reads builtin toggles once per builtin, polls them, and lights keys with the on look`() = runBlocking<Unit> {
        var muted = false
        var reads = 0
        val presses = mutableListOf<Boolean?>()
        val mute = ToggleBackend(read = { reads++; muted }, press = { current -> presses += current; muted = !muted; PressOutcome.OK })
        val service = service(LiveSources(toggles = mapOf(ToggleBuiltinId.Mute to mute)))
        val config = profile("""{"id":"m1","toggle":{"builtin":"mute","onLabel":"Muted","onIcon":"mute"}}""", """{"id":"m2","toggle":{"builtin":"mute"}}""")
        service.setProfile(config)
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(1, reads, "one read shared by both keys")
        assertEquals(listOf(WireKeyState("m1", on = false), WireKeyState("m2", on = false)), snapshot())
        assertTrue(LiveKeyService.TOGGLE_POLL_MS in timer.pendingDelays)

        assertEquals(PressOutcome.OK, service.pressToggle(config.key("m1")))
        assertEquals(listOf<Boolean?>(false), presses, "the press is told the last state")
        assertEquals(listOf(WireKeyState("m1", on = true, label = "Muted", icon = "mute"), WireKeyState("m2", on = true)), snapshot())
        assertTrue(LiveKeyService.TOGGLE_RECHECK_MS in timer.pendingDelays, "a second look after the press")

        muted = false // changed on the computer itself
        timer.advanceBy(LiveKeyService.TOGGLE_POLL_MS)
        assertEquals(listOf(WireKeyState("m1", on = false), WireKeyState("m2", on = false)), snapshot())
    }

    @Test
    fun `stateless builtins never light up, missing builtins answer not available`() = runBlocking<Unit> {
        val service = service(LiveSources(toggles = mapOf(ToggleBuiltinId.MeetingHand to ToggleBackend(press = { PressOutcome.OK }))))
        val config = profile("""{"id":"hand","toggle":{"builtin":"meetingHand"}}""", """{"id":"dnd","toggle":{"builtin":"doNotDisturb"}}""")
        service.setProfile(config)
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(PressOutcome.OK, service.pressToggle(config.key("hand")))
        assertEquals(emptyList(), snapshot())
        assertEquals(PressOutcome(ok = false, message = ReferenceCommandBuilder.NOT_AVAILABLE), service.pressToggle(config.key("dnd")))
    }

    @Test
    fun `custom toggles run on and off alternately, track their state, and survive a reload`() = runBlocking<Unit> {
        val service = service()
        val config = profile("""{"id":"c","toggle":{"on":{"type":"text","text":"on"},"off":{"type":"text","text":"off"},"onLabel":"ON"}}""")
        service.setProfile(config)
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(listOf(WireKeyState("c", on = false)), snapshot())
        service.pressToggle(config.key("c"))
        assertEquals(JsonPrimitive("on"), ran[0]["text"])
        assertEquals(listOf(WireKeyState("c", on = true, label = "ON")), snapshot())
        service.setProfile(config)
        assertEquals(listOf(WireKeyState("c", on = true, label = "ON")), snapshot())
        service.pressToggle(config.key("c"))
        assertEquals(JsonPrimitive("off"), ran[1]["text"])
        assertEquals(listOf(WireKeyState("c", on = false)), snapshot())
    }

    @Test
    fun `a failed custom action does not flip the toggle, a non-toggle key is refused`() = runBlocking<Unit> {
        val service = service(runAction = { PressOutcome(ok = false, message = "nope") })
        val config = profile(
            """{"id":"c","toggle":{"on":{"type":"text","text":"on"},"off":{"type":"text","text":"off"}}}""",
            """{"id":"x","action":{"type":"text","text":"x"}}""",
        )
        service.setProfile(config)
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(PressOutcome(ok = false, message = "nope"), service.pressToggle(config.key("c")))
        assertEquals(listOf(WireKeyState("c", on = false)), snapshot())
        assertFalse(service.pressToggle(config.key("x")).ok)
    }

    @Test
    fun `custom toggles without an action runner answer not available`() = runBlocking<Unit> {
        val service = service(runAction = null)
        val config = profile("""{"id":"c","toggle":{"on":{"type":"text","text":"on"},"off":{"type":"text","text":"off"}}}""")
        service.setProfile(config)
        assertEquals(PressOutcome(ok = false, message = ReferenceCommandBuilder.NOT_AVAILABLE), service.pressToggle(config.key("c")))
    }

    @Test
    fun toggleOverride() {
        val look = ToggleConfig.Builtin(ToggleBuiltinId.Mute, onLabel = "M", onIcon = "mute")
        assertEquals(WireKeyState("k"), toggleOverride("k", look, null).state)
        assertEquals(WireKeyState("k", on = false), toggleOverride("k", look, false).state)
        assertEquals(WireKeyState("k", on = true, label = "M", icon = "mute"), toggleOverride("k", look, true).state)
    }

    @Test
    fun `a key that is both toggle and live is a toggle, close stops everything`() {
        val keepAwake = ToggleBackend(read = { true }, press = { PressOutcome.OK })
        val service = service(LiveSources(toggles = mapOf(ToggleBuiltinId.KeepAwake to keepAwake)))
        service.setProfile(profile("""{"id":"k","toggle":{"builtin":"keepAwake"},"live":{"source":"clock"}}"""))
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(listOf(WireKeyState("k", on = true)), snapshot())
        service.close()
        assertEquals(emptyList(), snapshot())
        assertEquals(0, timer.pending)
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(emptyList(), snapshot(), "closed services stay stopped")
    }

    @Test
    fun `a reading that arrives after the readers stopped is dropped`() {
        lateinit var release: () -> Unit
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        release = { gate.complete(Unit) }
        val service = service(LiveSources(memory = { gate.await(); MemoryReading(total = 100, used = 50) }))
        service.setProfile(profile("""{"id":"mem","live":{"source":"memory"}}"""))
        service.hold(LiveKeyService.HOLD_PHONES, true)
        assertEquals(emptyList(), snapshot(), "still reading")
        service.hold(LiveKeyService.HOLD_PHONES, false)
        release()
        assertEquals(emptyList(), snapshot())
        assertEquals(0, timer.pending)
    }
}
