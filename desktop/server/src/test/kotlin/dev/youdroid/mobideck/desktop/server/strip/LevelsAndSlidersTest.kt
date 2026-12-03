package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.ExecutionResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.FakeLineSpawner
import dev.youdroid.mobideck.desktop.server.fakes.ManualRestartTimer
import dev.youdroid.mobideck.desktop.server.fakes.RecordingLevelControl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

/** Port of desktop-companion/src/strip/levels.test.ts and sliders.test.ts. */
class LevelsAndSlidersTest {
    private class Recording(val answer: (Command) -> ExecutionResult = { ExecutionResult(ok = true) }) : ActionRunner {
        val ran = mutableListOf<Command>()

        override suspend fun run(commands: List<Command>): ExecutionResult {
            ran += commands
            return commands.map(answer).firstOrNull { !it.ok } ?: ExecutionResult(ok = true)
        }
    }

    // --- levels.test.ts ---------------------------------------------------------------------------

    @Test
    fun `monitor commands - macOS JXA reads volume and DisplayServices brightness (read-only), Windows loop`() {
        assertEquals("/usr/bin/osascript", LevelScripts.levelsCommand(Platform.Mac)?.file)
        assertTrue("getVolumeSettings" in LevelScripts.MAC_LEVELS_JXA)
        assertTrue("DisplayServicesGetBrightness" in LevelScripts.MAC_LEVELS_JXA)
        assertFalse("SetBrightness" in LevelScripts.MAC_LEVELS_JXA)
        assertTrue("WmiMonitorBrightness" in PowerShell.scriptOf(LevelScripts.levelsCommand(Platform.Windows)!!)!!)
        assertEquals("42", LevelScripts.levelsCommand(Platform.Windows, HelperScripts.parentEnv(42))!!.env["MD_PARENT_PID"])
        assertNull(LevelScripts.levelsCommand(Platform.Unsupported))
    }

    @Test
    fun `parses readings, dropping null and out-of-range values`() {
        assertEquals(mapOf(SliderId.Volume to 0.42, SliderId.Brightness to 0.87), LevelScripts.parseLevelsLine("""{"volume":0.42,"brightness":0.87}"""))
        assertEquals(mapOf(SliderId.Brightness to 0.5), LevelScripts.parseLevelsLine("""{"volume":null,"brightness":0.5}"""))
        assertEquals(emptyMap(), LevelScripts.parseLevelsLine("""{"volume":7,"brightness":-1}"""))
        assertNull(LevelScripts.parseLevelsLine("nope"))
    }

    @Test
    fun `the source forwards readings while started`() {
        val spawner = FakeLineSpawner()
        val control = SystemLevelControl(Platform.Mac, Recording(), spawner = spawner, timer = ManualRestartTimer())
        val seen = mutableListOf<LevelsReading>()
        control.start { seen += it }
        val proc = spawner.procs.single()
        proc.line("""{"volume":0.5,"brightness":null}""")
        control.stop()
        proc.line("""{"volume":0.6}""")
        assertEquals(listOf(mapOf(SliderId.Volume to 0.5)), seen)
        assertTrue(proc.killed)
    }

    @Test
    fun `write commands keep values out of the script source (env only)`() {
        val volume = LevelScripts.macSetVolumeCommand(0.555)
        assertEquals("56", volume.env["MD_VALUE"])
        assertFalse("56" in volume.args.joinToString(" "))
        val up = LevelScripts.macBrightnessCommand(3)!!
        assertEquals("3", up.env["MD_STEPS"])
        assertTrue(up.args.any { "key code 144" in it })
        val down = LevelScripts.macBrightnessCommand(-40)!!
        assertEquals("16", down.env["MD_STEPS"], "never more than the full range")
        assertTrue(down.args.any { "key code 145" in it })
        assertNull(LevelScripts.macBrightnessCommand(0))
        assertEquals("0.2500", LevelScripts.windowsSetVolumeCommand(0.25).env["MD_VALUE"])
        assertEquals("100", LevelScripts.windowsSetBrightnessCommand(1.5).env["MD_VALUE"])
    }

    @Test
    fun `macOS - volume and brightness are both absolute (brightness via DisplayServices, no Accessibility)`() = runBlocking {
        val runner = Recording()
        val control = SystemLevelControl(Platform.Mac, runner, spawner = FakeLineSpawner())
        assertTrue(control.sliders.none { it.relative })
        assertEquals(0.33, control.apply(SliderId.Volume, 0.333, 0.9), 1e-9)
        assertEquals("33", runner.ran.last().env["MD_VALUE"])
        // No ASObjC prelude: under `use framework` set volume gets an ObjC object (-1700).
        assertFalse(runner.ran.last().args.any { "use framework" in it })

        assertEquals(0.75, control.apply(SliderId.Brightness, 0.75, 0.5), 1e-9)
        assertEquals("0.7500", runner.ran.last().env["MD_VALUE"])
        assertTrue(runner.ran.last().args.any { "DisplayServicesSetBrightness" in it })
        assertFalse(runner.ran.any { c -> c.args.any { "key code" in it } }, "no keystrokes when the direct path works")
    }

    @Test
    fun `macOS brightness falls back to 16 key steps when DisplayServices refuses`() = runBlocking {
        val runner = Recording { c ->
            if (c.args.any { "DisplayServicesSetBrightness" in it }) ExecutionResult(ok = false, message = "DisplayServices unavailable") else ExecutionResult(ok = true)
        }
        val control = SystemLevelControl(Platform.Mac, runner, spawner = FakeLineSpawner())
        // From 0.5 to 0.75 is +4 steps of 1/16.
        assertEquals(0.75, control.apply(SliderId.Brightness, 0.75, 0.5), 1e-9)
        assertEquals("4", runner.ran.last().env["MD_STEPS"])
        assertTrue(runner.ran.last().args.any { "key code 144" in it })
    }

    @Test
    fun `a failed write throws (the slider controller logs it and echoes the old value)`() {
        val control = SystemLevelControl(Platform.Mac, Recording { ExecutionResult(ok = false, message = "nope") }, spawner = FakeLineSpawner())
        val error = assertFailsWith<IllegalStateException> { runBlocking { control.apply(SliderId.Volume, 0.5, 0.2) } }
        assertEquals("nope", error.message)
    }

    @Test
    fun `Windows sliders exist (untested on real Windows), brightness waits for a reading`() {
        val windows = SystemLevelControl(Platform.Windows, Recording(), spawner = FakeLineSpawner())
        assertEquals(listOf(SliderId.Volume to false, SliderId.Brightness to true), windows.sliders.map { it.id to it.needsReading })
        assertEquals(emptyList(), SystemLevelControl(Platform.Unsupported, Recording(), spawner = FakeLineSpawner()).sliders)
    }

    // --- sliders.test.ts --------------------------------------------------------------------------

    private class Setup(val backend: RecordingLevelControl = RecordingLevelControl(), spec: SliderSpec = SliderSpec(SliderId.Volume, 0.01)) {
        val clock = FakeClock(1000)
        val values = mutableListOf<Double>()
        val errors = mutableListOf<String>()
        var available = 0

        // Unconfined: an apply runs up to its first suspension inside slide(), like the reference.
        val slider = SliderController(
            spec = spec,
            apply = { target, current -> backend.apply(spec.id, target, current) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clock = clock,
            onValue = { values += it },
            onAvailable = { available++ },
            onError = { errors += it },
        )
    }

    @Test
    fun `starts at the estimate, applies a slide and echoes the authoritative value`() = runBlocking {
        val s = Setup()
        s.backend.echo = { _, target, _ -> roundToStep(target, 0.01) }
        assertEquals(SliderController.INITIAL_ESTIMATE, s.slider.value())
        s.slider.slide(0.555)
        s.slider.idle()
        assertEquals(listOf(RecordingLevelControl.Apply(SliderId.Volume, 0.555, 0.5)), s.backend.applies)
        assertEquals(0.56, s.slider.value(), 1e-9)
        assertEquals(1, s.values.size)
        assertEquals(0.56, s.values.single(), 1e-9)
    }

    @Test
    fun `coalesces rapid slides - one apply in flight, then only the latest target`() = runBlocking {
        val s = Setup()
        val gate = CompletableDeferred<Unit>()
        s.backend.gate = gate
        s.slider.slide(0.1)
        s.slider.slide(0.2)
        s.slider.slide(0.3)
        s.slider.slide(1.7) // clamped
        assertEquals(1, s.backend.applied.size, "only one apply in flight")
        s.backend.gate = null
        gate.complete(Unit)
        s.slider.idle()
        assertEquals(listOf(0.1, 1.0), s.backend.applied.map { it.second })
        assertEquals(listOf(1.0), s.values, "echoes once the latest target is applied")
    }

    @Test
    fun `follows external changes, but ignores readings during and right after its own apply`() = runBlocking {
        val s = Setup()
        val gate = CompletableDeferred<Unit>()
        s.slider.reading(0.3) // the first reading is always taken
        assertEquals(listOf(0.3), s.values)
        s.slider.reading(0.302) // below half a step: no echo
        assertEquals(listOf(0.3), s.values)
        s.backend.gate = gate
        s.slider.slide(0.8)
        s.slider.reading(0.3) // stale, apply in flight
        gate.complete(Unit)
        s.slider.idle()
        s.slider.reading(0.3) // still within the grace period
        assertEquals(0.8, s.slider.value())
        s.clock.advance(SliderController.READING_GRACE_MS + 1)
        s.slider.reading(0.2) // volume keys on the computer
        assertEquals(0.2, s.slider.value())
        assertEquals(listOf(0.3, 0.8, 0.2), s.values)
    }

    @Test
    fun `logs a failed apply and echoes the previous value (the phone snaps back)`() = runBlocking {
        val s = Setup()
        s.backend.failure = "backend failed"
        s.slider.slide(0.9)
        s.slider.idle()
        assertEquals(listOf(0.5), s.values)
        assertTrue(s.errors.single().startsWith("volume: backend failed"), s.errors.toString())
    }

    @Test
    fun `needsReading sliders become available on their first reading`() {
        val s = Setup(spec = SliderSpec(SliderId.Brightness, 0.01, needsReading = true))
        assertFalse(s.slider.available())
        s.slider.reading(0.7)
        assertTrue(s.slider.available())
        assertEquals(1, s.available)
    }

    @Test
    fun `clamp and step rounding`() {
        assertEquals(1.0, clamp01(1.7))
        assertEquals(0.0, clamp01(-0.2))
        assertEquals(0.5, roundToStep(0.49, 0.0625), 1e-9)
    }
}
