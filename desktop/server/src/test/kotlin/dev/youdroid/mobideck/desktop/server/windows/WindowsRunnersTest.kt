package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ProcessOutcome
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedWindowsProcess
import dev.youdroid.mobideck.desktop.server.live.OutputResult
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import org.junit.Assume

/** The one-shot process seams over [WindowsProcess]: each keeps the contract of what it replaces. */
class WindowsRunnersTest {
    private val command = PowerShell.command(PowerShellScript.constant("probe", "Get-Date"))

    @Test
    fun `the launcher maps process results to the action runner's outcomes`() = runBlocking {
        val process = ScriptedWindowsProcess()
        val launcher = WindowsProcessLauncher(process)
        assertEquals(ProcessOutcome.Succeeded, launcher.launch(command, 15_000))
        process.fallback = ProcessResult.failed(2, "boom")
        assertEquals(ProcessOutcome.Failed("boom"), launcher.launch(command, 15_000))
        process.fallback = ProcessResult.NOT_STARTED
        assertEquals(ProcessOutcome.NotFound, launcher.launch(command, 15_000))
        process.fallback = ProcessResult(exitCode = null, stderr = "slow", timedOut = true)
        assertEquals(ProcessOutcome.TimedOut("slow"), launcher.launch(command, 15_000))
        assertEquals(listOf(15_000L), process.requests.map { it.timeoutMs }.distinct())
        assertEquals(listOf(null), process.requests.map { it.stdin }.distinct(), "stdin closed at once")
    }

    @Test
    fun `the output runner answers -1 when the reader did not start or timed out`() = runBlocking {
        val process = ScriptedWindowsProcess(ProcessResult.succeeded("3\r\n"))
        val runner = WindowsOutputRunner(process)
        assertEquals(OutputResult(0, "3\r\n"), runner.run(command))
        process.fallback = ProcessResult.failed(1)
        assertEquals(1, runner.run(command).code)
        process.fallback = ProcessResult.NOT_STARTED
        assertEquals(-1, runner.run(command).code)
        process.fallback = ProcessResult(exitCode = null, timedOut = true)
        assertEquals(-1, runner.run(command).code)
        assertEquals(8_000L, process.requests.first().timeoutMs)
        assertEquals(256 * 1024, process.requests.first().maxOutputBytes)
    }

    @Test
    fun `the capture runner returns stdout and throws on every failure, like ProcessCaptureRunner`() {
        val process = ScriptedWindowsProcess(ProcessResult.succeeded("{\"text\":\"hi\"}"))
        val runner = WindowsCaptureRunner(process, maxOutput = 16)
        assertEquals("{\"text\":\"hi\"}", runner.run(command))
        assertEquals(5_000L, process.requests.single().timeoutMs)
        assertEquals(17, process.requests.single().maxOutputBytes, "one byte over the cap tells 'too large' apart")
        process.fallback = ProcessResult.succeeded("x".repeat(16))
        assertEquals("x".repeat(16), runner.run(command))
        for (bad in listOf(
            ProcessResult.succeeded("x".repeat(17)),
            ProcessResult.succeeded("é".repeat(9)), // 18 UTF-8 bytes
            ProcessResult.failed(1),
            ProcessResult.NOT_STARTED,
            ProcessResult(exitCode = null, timedOut = true),
        )) {
            process.fallback = bad
            assertFailsWith<IOException>(bad.toString()) { runner.run(command) }
        }
    }

    /** Windows CI only: the real powershell.exe decodes -EncodedCommand byte for byte (read-only; prints and exits). */
    @Test
    fun `on Windows - quotes, spaces and Unicode reach PowerShell intact, values through env and stdin`() = runBlocking {
        Assume.assumeTrue(Platform.current() == Platform.Windows)
        val script = PowerShellScript.constant(
            "echo",
            "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; [Console]::InputEncoding = [System.Text.Encoding]::UTF8; " +
                "[Console]::Out.Write(\"[\" + \$env:MD_VALUE + \"|\" + [Console]::In.ReadToEnd() + \"] 'q' \" + '\"dq\"')",
        )
        val result = PowerShellRunner().run(script, env = mapOf("MD_VALUE" to "a \"b\" é 👍"), stdin = "line ü")
        assertEquals(0, result.exitCode, result.stderr)
        assertEquals("[a \"b\" é 👍|line ü] 'q' \"dq\"", result.stdout)
        val sta = PowerShellRunner().run(PowerShellScript.constant("apartment", "[Console]::Out.Write([Threading.Thread]::CurrentThread.ApartmentState)"), sta = true)
        assertEquals("STA", sta.stdout)
        assertEquals(Command("powershell.exe", PowerShell.FLAGS + listOf("-EncodedCommand", PowerShell.encode("x"))), PowerShell.command(PowerShellScript.constant("x", "x")))
    }
}
