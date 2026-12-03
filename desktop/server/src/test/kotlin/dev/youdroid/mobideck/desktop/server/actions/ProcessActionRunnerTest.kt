package dev.youdroid.mobideck.desktop.server.actions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

// Port of desktop-companion/src/actions/executor.test.ts, plus the runner's ordering rules with a
// fake launcher (nothing is started) and one harmless real process.
class ProcessActionRunnerTest {
    private class FakeLauncher(private val outcomes: Map<String, ProcessOutcome> = emptyMap()) : ProcessLauncher {
        val launched = mutableListOf<Pair<Command, Long>>()

        override suspend fun launch(command: Command, timeoutMs: Long): ProcessOutcome {
            launched += command to timeoutMs
            return outcomes[command.file] ?: ProcessOutcome.Succeeded
        }
    }

    @Test
    fun `turns the osascript assistive-access error into an actionable message`() {
        val stderr = "45:120: execution error: System Events got an error: osascript is not allowed assistive access. (-1719)"
        assertEquals(ActionFailures.accessibilityHint(), ActionFailures.describe(ProcessOutcome.Failed(stderr)))
        assertEquals(ActionFailures.accessibilityHint(), ActionFailures.describe(ProcessOutcome.Failed("… not allowed to send keystrokes. (1002)")))
    }

    @Test
    fun `reports missing tools, timeouts and generic failures`() {
        assertTrue("not found" in ActionFailures.describe(ProcessOutcome.NotFound))
        assertEquals("Action timed out", ActionFailures.describe(ProcessOutcome.TimedOut("")))
        assertEquals(
            "Action failed: Unable to find application named Foo",
            ActionFailures.describe(ProcessOutcome.Failed("Unable to find application named Foo\nmore")),
        )
        assertEquals("Action failed", ActionFailures.describe(ProcessOutcome.Failed("  ")))
    }

    @Test
    fun `the accessibility hint names the responsible app and says to quit and reopen it`() {
        val hint = ActionFailures.accessibilityHint("Android Studio")
        assertTrue("Allow \"Android Studio\" in System Settings > Privacy & Security > Accessibility" in hint)
        assertTrue(hint.endsWith("quit and reopen Android Studio."))
        assertTrue(hint.length <= 200)
    }

    @Test
    fun `the hint falls back to the app that started MobiDeck`() {
        val hint = ActionFailures.accessibilityHint(null)
        assertTrue("the app that started MobiDeck (your terminal)" in hint)
        assertTrue("quit and reopen that app" in hint)
        assertTrue(hint.length <= 200)
        assertTrue(ActionFailures.accessibilityHint("X".repeat(300)).length <= 200)
    }

    @Test
    fun `describe uses the injected hint`() {
        val hint = ActionFailures.accessibilityHint("MobiDeck")
        assertEquals(hint, ActionFailures.describe(ProcessOutcome.Failed("osascript is not allowed assistive access. (-1719)"), hint))
    }

    @Test
    fun `runs in order with the delays, a 15 s timeout each, and stops at the first failure`() = runTest {
        val launcher = FakeLauncher(mapOf("fails" to ProcessOutcome.Failed("boom")))
        val runner = ProcessActionRunner(launcher = launcher)
        val result = runner.run(
            listOf(Command("first", emptyList()), Command("fails", emptyList(), delayBeforeMs = 250), Command("never", emptyList())),
        )
        assertEquals(ExecutionResult(ok = false, message = "Action failed: boom"), result)
        assertEquals(listOf("first", "fails"), launcher.launched.map { it.first.file })
        assertEquals(listOf(15_000L, 15_000L), launcher.launched.map { it.second })
        assertEquals(250L, currentTime)
    }

    @Test
    fun `flags an Accessibility refusal so the window can explain it`() = runTest {
        val launcher = FakeLauncher(mapOf("/usr/bin/osascript" to ProcessOutcome.Failed("not allowed assistive access (-25211)")))
        val result = ProcessActionRunner({ "Terminal" }, launcher).run(listOf(Command("/usr/bin/osascript", emptyList())))
        assertEquals(ExecutionResult(ok = false, message = ActionFailures.accessibilityHint("Terminal"), accessibilityBlocked = true), result)
    }

    @Test
    fun `the dry run starts nothing and never logs env values`() = runTest {
        val lines = mutableListOf<String>()
        val result = DryRunActionRunner(lines::add).run(listOf(Command("/usr/bin/osascript", listOf("-e", "x"), mapOf("MD_TEXT" to "secret"))))
        assertEquals(ExecutionResult(ok = true), result)
        assertFalse(lines.single().contains("secret"))
        assertTrue("MD_TEXT" in lines.single())
    }

    @Test
    fun `the system launcher passes argv and env without a shell and maps exit codes`() = runTest {
        if (Platform.current() == Platform.Windows) return@runTest
        val launcher = SystemProcessLauncher
        assertEquals(ProcessOutcome.Succeeded, launcher.launch(Command("/bin/sh", listOf("-c", "test \"\$MD_X\" = 'a b'"), mapOf("MD_X" to "a b")), 5_000))
        assertEquals(ProcessOutcome.Failed("nope\n"), launcher.launch(Command("/bin/sh", listOf("-c", "echo nope >&2; exit 3")), 5_000))
        assertEquals(ProcessOutcome.NotFound, launcher.launch(Command("/definitely/not/here", emptyList()), 5_000))
        assertTrue(launcher.launch(Command("/bin/sh", listOf("-c", "sleep 5")), 200) is ProcessOutcome.TimedOut)
    }
}
