package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

// Port of desktop-companion/src/remote-input/service.test.ts.
class HelperInputInjectorTest {
    private class RecordingBackend : InputBackend {
        val sent = mutableListOf<InputCommand>()
        var closed = 0
        var reply: HelperReply = HelperReply.Ok("")
        var failure: Exception? = null

        /** Runs after the injector's own check and before the gate (another thread switching off). */
        var beforeGate: () -> Unit = {}

        override suspend fun send(command: InputCommand, gate: () -> SendGate): HelperReply {
            failure?.let { throw it }
            beforeGate()
            if (gate() == SendGate.Refuse) return HelperReply.Refused
            sent += command
            return reply
        }

        override fun close() {
            closed++
        }
    }

    private class Setup(scope: CoroutineScope) {
        var now = 0L
        val backend = RecordingBackend()
        val blocked = mutableListOf<Long>()
        val input = HelperInputInjector(backend, scope, { now }, { "Terminal" }) { blocked += now }
    }

    private fun TestScope.setup() = Setup(backgroundScope)

    private fun button(button: PointerButton, down: Boolean) = InputCommand.Button(button, down)

    @Test
    fun `moves and scrolls with integer deltas, carrying the fractions`() = runTest {
        val s = setup()
        assertEquals(InputOutcome.OK, s.input.pointer(0.4, 0.0))
        assertEquals(InputOutcome.OK, s.input.pointer(0.4, 0.0))
        assertTrue(s.backend.sent.isEmpty(), "sub-pixel moves accumulate instead of being sent")
        s.input.pointer(0.4, -2.5)
        s.input.scroll(0.0, 40.0)
        assertEquals(listOf(InputCommand.Move(1.0, -2.0), InputCommand.Scroll(0.0, 40.0)), s.backend.sent)
    }

    @Test
    fun `scales pointer and scroll by the pointer speed`() = runTest {
        val s = setup()
        s.input.setPointerSpeed(2.0)
        s.input.pointer(10.0, -5.0)
        s.input.setPointerSpeed(0.5)
        s.input.scroll(0.0, 10.0)
        assertEquals(listOf(InputCommand.Move(20.0, -10.0), InputCommand.Scroll(0.0, 5.0)), s.backend.sent)
    }

    @Test
    fun `a click is down plus up, and down and up hold the button for drags`() = runTest {
        val s = setup()
        s.input.click(PointerButton.Right, ClickState.Click)
        s.input.click(PointerButton.Left, ClickState.Down)
        s.input.pointer(5.0, 0.0)
        s.input.click(PointerButton.Left, ClickState.Up)
        s.input.click(PointerButton.Left, ClickState.Up) // not held: nothing sent
        assertEquals(
            listOf(
                button(PointerButton.Right, true), button(PointerButton.Right, false), button(PointerButton.Left, true),
                InputCommand.Move(5.0, 0.0), button(PointerButton.Left, false),
            ),
            s.backend.sent,
        )
    }

    @Test
    fun `a repeated down only restarts the safety timer`() = runTest {
        val s = setup()
        s.input.click(PointerButton.Left, ClickState.Down)
        advanceTimeBy(HelperInputInjector.STUCK_BUTTON_RELEASE_MS - 1)
        s.input.click(PointerButton.Left, ClickState.Down)
        assertEquals(1, s.backend.sent.size)
        advanceTimeBy(HelperInputInjector.STUCK_BUTTON_RELEASE_MS - 1)
        runCurrent()
        assertEquals(1, s.backend.sent.size, "the first timer was replaced, not left running")
    }

    @Test
    fun `releases a button left down after the stuck-button time`() = runTest {
        val s = setup()
        s.input.click(PointerButton.Middle, ClickState.Down)
        advanceTimeBy(HelperInputInjector.STUCK_BUTTON_RELEASE_MS - 1)
        runCurrent()
        assertEquals(1, s.backend.sent.size)
        advanceTimeBy(2)
        assertEquals(button(PointerButton.Middle, false), s.backend.sent.last())
        s.input.click(PointerButton.Middle, ClickState.Up)
        assertEquals(2, s.backend.sent.size, "the late up is not sent twice")
    }

    @Test
    fun `a click while the button is held finishes the drag`() = runTest {
        val s = setup()
        s.input.click(PointerButton.Left, ClickState.Down)
        s.input.click(PointerButton.Left, ClickState.Click)
        assertEquals(listOf<InputCommand>(button(PointerButton.Left, true), button(PointerButton.Left, false)), s.backend.sent)
    }

    @Test
    fun `releaseAll lets go of every held button and cancels the timers`() = runTest {
        val s = setup()
        s.input.click(PointerButton.Left, ClickState.Down)
        s.input.click(PointerButton.Right, ClickState.Down)
        s.input.releaseAll()
        assertEquals(listOf<InputCommand>(button(PointerButton.Left, false), button(PointerButton.Right, false)), s.backend.sent.drop(2))
        advanceTimeBy(HelperInputInjector.STUCK_BUTTON_RELEASE_MS * 2)
        assertEquals(4, s.backend.sent.size, "no timer fires after releaseAll")
    }

    @Test
    fun `types text and keys with modifiers de-duplicated`() = runTest {
        val s = setup()
        s.input.typeText("hi\n")
        s.input.typeKey("c", listOf(Modifier.Cmd, Modifier.Cmd, Modifier.Shift))
        assertEquals(listOf(InputCommand.Text("hi\n"), InputCommand.Key("c", listOf(Modifier.Cmd, Modifier.Shift))), s.backend.sent)
    }

    @Test
    fun `refuses everything while switched off, and switching off releases and stops the helper`() = runTest {
        val s = setup()
        s.input.click(PointerButton.Left, ClickState.Down)
        s.input.setEnabled(false)
        assertEquals(button(PointerButton.Left, false), s.backend.sent.last())
        assertEquals(1, s.backend.closed)
        assertEquals(InputOutcome(ok = false, message = REMOTE_INPUT_OFF), s.input.pointer(5.0, 5.0))
        assertEquals(2, s.backend.sent.size)
    }

    @Test
    fun `while off nothing is posted but letting go, and switching on works again`() = runTest {
        val s = setup()
        s.input.setEnabled(false)
        val events = listOf<suspend () -> InputOutcome>(
            { s.input.scroll(0.0, 3.0) },
            { s.input.click(PointerButton.Right, ClickState.Click) },
            { s.input.click(PointerButton.Left, ClickState.Down) },
            { s.input.typeText("hi") },
            { s.input.typeKey("a", listOf(Modifier.Cmd)) },
        )
        for (event in events) {
            s.now += HelperInputInjector.FAILURE_REPORT_INTERVAL_MS // every refusal is reported
            assertEquals(InputOutcome(ok = false, message = REMOTE_INPUT_OFF), event())
        }
        assertEquals(emptyList<InputCommand>(), s.backend.sent)
        // The refused `down` still arms the safety timer (as the reference); letting go is always allowed.
        advanceTimeBy(HelperInputInjector.STUCK_BUTTON_RELEASE_MS + 1)
        runCurrent()
        assertEquals(listOf<InputCommand>(button(PointerButton.Left, false)), s.backend.sent)

        s.input.setEnabled(true)
        assertEquals(InputOutcome.OK, s.input.pointer(2.0, 0.0))
        assertEquals(InputCommand.Move(2.0, 0.0), s.backend.sent.last())
    }

    @Test
    fun `an event that passed the switch while it was being turned off is refused, not posted`() = runTest {
        val s = setup()
        s.backend.beforeGate = {
            s.backend.beforeGate = {}
            s.input.setEnabled(false) // on another thread, between the injector's check and the write
        }
        assertEquals(InputOutcome(ok = false, message = REMOTE_INPUT_OFF), s.input.pointer(5.0, 0.0))
        assertTrue(s.backend.sent.isEmpty(), "nothing posted after off")
        assertEquals(1, s.backend.closed)
    }

    @Test
    fun `a starting injector honours the switch it was created with`() = runTest {
        val backend = RecordingBackend()
        val input = HelperInputInjector(backend, backgroundScope, { 0L }, enabled = false)
        assertEquals(InputOutcome(ok = false, message = REMOTE_INPUT_OFF), input.typeText("x"))
        assertEquals(emptyList<InputCommand>(), backend.sent)
    }

    @Test
    fun `a backend that throws answers Remote input failed, throttled`() = runTest {
        val s = setup()
        s.backend.failure = IllegalStateException("pipe gone")
        assertEquals(InputOutcome(ok = false, message = HelperInputInjector.INPUT_FAILED), s.input.typeText("x"))
        assertEquals(InputOutcome.OK, s.input.typeText("y"), "repeats inside the interval are dropped quietly")
    }

    @Test
    fun `reports Accessibility blocks with the hint, at most once per interval`() = runTest {
        val s = setup()
        s.backend.reply = HelperReply.AccessibilityBlocked
        val first = s.input.pointer(5.0, 0.0)
        assertFalse(first.ok)
        assertTrue("Allow \"Terminal\" in System Settings > Privacy & Security > Accessibility" in first.message.orEmpty())
        assertEquals(InputOutcome.OK, s.input.pointer(5.0, 0.0), "repeats are dropped quietly (no error flood at 120/s)")
        assertEquals(1, s.blocked.size)
        s.now += HelperInputInjector.FAILURE_REPORT_INTERVAL_MS
        assertFalse(s.input.typeText("x").ok)
        assertEquals(2, s.blocked.size)
    }

    @Test
    fun `passes helper errors through`() = runTest {
        val s = setup()
        s.backend.reply = HelperReply.Error("Windows blocked the input")
        assertEquals(InputOutcome(ok = false, message = "Windows blocked the input"), s.input.click(PointerButton.Left, ClickState.Click))
    }

    @Test
    fun `answers unsupported platforms without a backend`() = runTest {
        val input = HelperInputInjector.create(Platform.Unsupported, backgroundScope)
        assertEquals(InputOutcome(ok = false, message = ReferenceCommandBuilder.UNSUPPORTED_PLATFORM), input.pointer(3.0, 3.0))
        input.close()
    }

    @Test
    fun `close releases held buttons and closes the backend`() = runTest {
        val s = setup()
        s.input.click(PointerButton.Left, ClickState.Down)
        s.input.close()
        assertEquals(button(PointerButton.Left, false), s.backend.sent.last())
        assertEquals(1, s.backend.closed)
    }

    // ---- with the helper backend over a fake child process (nothing is posted) ----

    @Test
    fun `writes encoded lines to one persistent mac helper, in order`() = runTest {
        val fake = FakeHelperSpawner()
        val backend = HelperInputBackend(Platform.Mac, fake, dryRun = true)
        val input = HelperInputInjector(backend, backgroundScope)
        input.pointer(3.0, 4.0)
        input.click(PointerButton.Left, ClickState.Click)
        input.typeKey("v", listOf(Modifier.Cmd))
        input.typeText("ok")
        assertEquals(listOf("m 3 4", "b l d", "b l u", "k 9 1048576", "t ${Base64.getEncoder().encodeToString("ok".toByteArray())}"), fake.lines)
        assertEquals(1, fake.specs.size)
        assertEquals("/usr/bin/osascript", fake.specs[0].file)
        assertEquals(mapOf("MD_INPUT_DRY_RUN" to "1"), fake.specs[0].env)
        input.close()
        assertTrue(fake.children[0].ended)
    }

    @Test
    fun `uses the windows helper and refuses keys missing on a platform before spawning`() = runTest {
        val fake = FakeHelperSpawner()
        val macBackend = HelperInputBackend(Platform.Mac, fake)
        assertEquals(
            HelperReply.Error("Not available on this computer: \"f22\" does not exist on macOS"),
            macBackend.send(InputCommand.Key("f22", emptyList())),
        )
        assertEquals(0, fake.specs.size)
        val windowsBackend = HelperInputBackend(Platform.Windows, fake)
        windowsBackend.send(InputCommand.Scroll(0.0, -12.0))
        assertEquals("powershell.exe", fake.specs[0].file)
        assertEquals(listOf("s 0 -12"), fake.lines)
        windowsBackend.close()
    }
}
