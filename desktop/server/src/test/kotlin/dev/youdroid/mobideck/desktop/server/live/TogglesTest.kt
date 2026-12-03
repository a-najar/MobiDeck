package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingToggleActions
import java.io.IOException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Port of desktop-companion/src/live/toggles.test.ts and the state half of live/meeting.test.ts (all fakes). */
class TogglesTest {
    private val home = Path.of("/Users/test")

    private fun JsonObject.text(field: String) = (this[field] as JsonPrimitive).content

    // ---- parsing ----

    @Test
    fun `volume settings`() {
        assertEquals(VolumeSettings(outputMuted = false, inputVolume = 75), parseVolumeSettings("output volume:44, input volume:75, alert volume:100, output muted:false"))
        assertEquals(VolumeSettings(outputMuted = true), parseVolumeSettings("output volume:44, input volume:missing value, alert volume:100, output muted:true"))
        assertNull(parseVolumeSettings(""))
    }

    @Test
    fun `Focus assertions`() {
        assertEquals(true, parseFocusAssertions("""{"data":[{"storeAssertionRecords":[{"x":1}]}]}"""))
        assertEquals(false, parseFocusAssertions("""{"data":[{"storeAssertionRecords":[]}]}"""))
        assertEquals(false, parseFocusAssertions("""{"data":[{}]}"""))
        assertNull(parseFocusAssertions("{}"))
        assertNull(parseFocusAssertions("nope"))
    }

    @Test
    fun `Zoom's Meeting menu titles`() {
        assertEquals(MeetingState(muted = true, cameraOn = false, handRaised = false), parseZoomMeetingMenu("""["Unmute Audio","Start Video","Raise Hand"]"""))
        assertEquals(MeetingState(muted = false, cameraOn = true, handRaised = true), parseZoomMeetingMenu("""["Mute Audio","Stop Video","Lower Hand"]"""))
        assertNull(parseZoomMeetingMenu(""), "Zoom not running")
        assertNull(parseZoomMeetingMenu("""["Preferences"]"""), "no meeting")
        assertNull(parseZoomMeetingMenu("oops"))
    }

    // ---- system toggles (macOS) ----

    @Test
    fun `mute reads output muted and flips with the mute action`() = runBlocking<Unit> {
        val runner = FakeOutputRunner { OutputResult(0, "output volume:44, input volume:60, alert volume:100, output muted:true") }
        val actions = RecordingToggleActions()
        val toggles = systemToggleBackends(Platform.Mac, runner, actions, home)
        assertEquals(true, toggles.getValue(ToggleBuiltinId.Mute).read!!())
        assertEquals(PressOutcome.OK, toggles.getValue(ToggleBuiltinId.Mute).press(true))
        assertEquals("mute", actions.actions.single().text("command"))
        // Through the real builder the action is the reference's AppleScript.
        val built = ReferenceCommandBuilder().build(actions.actions.single(), Platform.Mac)
        assertTrue(built.toString().contains("output muted"))
    }

    @Test
    fun `mute and mic share one volume read, re-read after a press`() = runBlocking<Unit> {
        var now = 0L
        val runner = FakeOutputRunner { OutputResult(0, "output volume:44, input volume:60, alert volume:100, output muted:false") }
        val toggles = systemToggleBackends(Platform.Mac, runner, RecordingToggleActions(), home, now = { now })
        toggles.getValue(ToggleBuiltinId.Mute).read!!()
        toggles.getValue(ToggleBuiltinId.MicMute).read!!()
        assertEquals(1, runner.calls.size)
        toggles.getValue(ToggleBuiltinId.Mute).press(false)
        toggles.getValue(ToggleBuiltinId.Mute).read!!()
        assertEquals(2, runner.calls.size, "a press drops the cached read")
        now = 501
        toggles.getValue(ToggleBuiltinId.MicMute).read!!()
        assertEquals(3, runner.calls.size, "older than 500 ms")
    }

    @Test
    fun `mute and mic read in parallel share one osascript process`() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val runner = OutputRunner {
            calls.incrementAndGet()
            gate.await()
            OutputResult(0, "output volume:44, input volume:60, alert volume:100, output muted:true")
        }
        val toggles = systemToggleBackends(Platform.Mac, runner, RecordingToggleActions(), home, now = { 0L })
        val mute = async(Dispatchers.Default) { toggles.getValue(ToggleBuiltinId.Mute).read!!() }
        val mic = async(Dispatchers.Default) { toggles.getValue(ToggleBuiltinId.MicMute).read!!() }
        withTimeout(5_000) { while (calls.get() == 0) delay(5) }
        delay(100) // the second reader has joined the read in flight
        gate.complete(Unit)
        assertEquals(true, mute.await())
        assertEquals(false, mic.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun `a read in flight when a key is pressed is not cached, so the next read sees the press`() = runBlocking<Unit> {
        val firstGate = CompletableDeferred<Unit>()
        val muted = java.util.concurrent.atomic.AtomicBoolean(false)
        val calls = AtomicInteger()
        val runner = OutputRunner {
            val state = muted.get() // what the process sees when it starts
            if (calls.incrementAndGet() == 1) firstGate.await()
            OutputResult(0, "output volume:44, input volume:60, alert volume:100, output muted:$state")
        }
        val actions = RecordingToggleActions()
        val toggles = systemToggleBackends(Platform.Mac, runner, actions, home, now = { 0L })
        val mute = toggles.getValue(ToggleBuiltinId.Mute)
        val pollBeforePress = async(Dispatchers.Default) { mute.read!!() } // started before the press
        withTimeout(5_000) { while (calls.get() == 0) delay(5) }
        mute.press(false)
        muted.set(true)
        // The older read completes now with the state from before the press...
        firstGate.complete(Unit)
        assertEquals(false, pollBeforePress.await())
        // ...but the read after the press runs a fresh process and sees the new state.
        assertEquals(true, mute.read!!())
        assertEquals(2, calls.get())
    }

    @Test
    fun `mic mute - input volume 0 is muted, a press mutes, the next restores the last level`() = runBlocking<Unit> {
        var input = 60
        var now = 0L
        val runner = FakeOutputRunner { OutputResult(0, "output volume:44, input volume:$input, alert volume:100, output muted:false") }
        val actions = RecordingToggleActions()
        val toggles = systemToggleBackends(Platform.Mac, runner, actions, home, now = { now += 1_000; now })
        val mic = toggles.getValue(ToggleBuiltinId.MicMute)
        assertEquals(false, mic.read!!())
        mic.press(false)
        assertEquals(mapOf("MD_VALUE" to "0"), actions.commands[0].single().env)
        assertTrue(actions.commands[0].single().args.none { it.contains("\"0\"") }, "the level travels in MD_VALUE")
        input = 0
        assertEquals(true, mic.read!!())
        mic.press(true)
        assertEquals(mapOf("MD_VALUE" to "60"), actions.commands[1].single().env, "restores the level seen before muting")
        val fresh = systemToggleBackends(Platform.Mac, runner, actions, home)
        fresh.getValue(ToggleBuiltinId.MicMute).press(true)
        assertEquals(mapOf("MD_VALUE" to DEFAULT_MIC_LEVEL.toString()), actions.commands[2].single().env)
    }

    @Test
    fun `keep awake - state is the marked caffeinate, a press runs the catalogue script`() = runBlocking<Unit> {
        var code = 0
        val runner = FakeOutputRunner { OutputResult(code, "") }
        val actions = RecordingToggleActions()
        val keepAwake = systemToggleBackends(Platform.Mac, runner, actions, home).getValue(ToggleBuiltinId.KeepAwake)
        assertEquals(true, keepAwake.read!!())
        assertEquals(listOf("-f", "-x", "/usr/bin/caffeinate $MAC_KEEP_AWAKE_ARGS"), runner.calls[0].args)
        code = 1
        assertEquals(false, keepAwake.read!!())
        code = 2
        assertNull(keepAwake.read!!())
        keepAwake.press(false)
        assertEquals(MAC_KEEP_AWAKE, actions.actions.single().text("command"))
        assertEquals("shell", actions.actions.single().text("type"))
    }

    @Test
    fun `Focus - read from the assertions file when readable, never switched`() = runBlocking<Unit> {
        val paths = mutableListOf<Path>()
        val toggles = systemToggleBackends(Platform.Mac, FakeOutputRunner { OutputResult(0, "") }, RecordingToggleActions(), home, readText = { path ->
            paths.add(path)
            """{"data":[{"storeAssertionRecords":[{}]}]}"""
        })
        val focus = toggles.getValue(ToggleBuiltinId.DoNotDisturb)
        assertEquals(true, focus.read!!())
        assertEquals(listOf(Path.of("/Users/test/Library/DoNotDisturb/DB/Assertions.json")), paths)
        assertEquals(PressOutcome(ok = false, message = FOCUS_NOT_SWITCHABLE), focus.press(true))
        val blocked = systemToggleBackends(Platform.Mac, FakeOutputRunner { OutputResult(0, "") }, RecordingToggleActions(), home, readText = { throw IOException("EPERM") })
        assertNull(blocked.getValue(ToggleBuiltinId.DoNotDisturb).read!!())
    }

    @Test
    fun `Windows - mute key only, stateless, unsupported - nothing`() = runBlocking<Unit> {
        val runner = FakeOutputRunner { OutputResult(0, "") }
        val actions = RecordingToggleActions()
        val windows = systemToggleBackends(Platform.Windows, runner, actions, home)
        assertEquals(setOf(ToggleBuiltinId.Mute), windows.keys)
        assertNull(windows.getValue(ToggleBuiltinId.Mute).read)
        windows.getValue(ToggleBuiltinId.Mute).press(null)
        assertEquals("mute", actions.actions.single().text("command"))
        assertEquals(emptyMap(), systemToggleBackends(Platform.Unsupported, runner, actions, home))
    }

    @Test
    fun `presses go through the real builder and runner (a failure comes back as the press result)`() = runBlocking<Unit> {
        val runner = RecordingActionRunner()
        val actions = ToggleActions.of(ReferenceCommandBuilder(), runner, Platform.Mac)
        assertEquals(PressOutcome.OK, actions.runAction(JsonObject(mapOf("type" to JsonPrimitive("media"), "command" to JsonPrimitive("mute")))))
        assertEquals("/usr/bin/osascript", runner.runs.single().single().file)
        val unavailable = ToggleActions.of(ReferenceCommandBuilder(), runner, Platform.Unsupported)
        assertFalse(unavailable.runAction(JsonObject(mapOf("type" to JsonPrimitive("media"), "command" to JsonPrimitive("mute")))).ok)
        assertEquals(1, runner.runs.size, "nothing ran")
        assertEquals(PressOutcome.OK, actions.runCommands(listOf(Command("x", emptyList()))))
    }

    // ---- meeting state ----

    @Test
    fun `meeting state is read on macOS only, without launching Zoom`() = runBlocking<Unit> {
        val runner = FakeOutputRunner { OutputResult(0, """["Unmute Audio"]""") }
        val reader = assertNotNull(systemMeetingState(Platform.Mac, runner))
        assertEquals(MeetingState(muted = true), reader.read())
        assertTrue(runner.calls[0].args.joinToString(" ").contains("running()"))
        assertNull(systemMeetingState(Platform.Windows, runner))
    }

    @Test
    fun `meeting toggles press the auto shortcut and read the matching field`() = runBlocking<Unit> {
        val actions = RecordingToggleActions()
        val backends = meetingToggleBackends(actions) { MeetingState(muted = true, cameraOn = false) }
        assertEquals(true, backends.getValue(ToggleBuiltinId.MeetingMute).read!!())
        assertEquals(false, backends.getValue(ToggleBuiltinId.MeetingCamera).read!!())
        assertNull(backends.getValue(ToggleBuiltinId.MeetingHand).read!!())
        assertEquals(PressOutcome.OK, backends.getValue(ToggleBuiltinId.MeetingMute).press(true))
        assertEquals(mapOf("type" to "meeting", "command" to "toggleMute"), actions.actions.single().mapValues { (it.value as JsonPrimitive).content })
        val stateless = meetingToggleBackends(RecordingToggleActions(), null)
        assertNull(stateless.getValue(ToggleBuiltinId.MeetingHand).read, "unreadable: a stateless key")
    }
}
