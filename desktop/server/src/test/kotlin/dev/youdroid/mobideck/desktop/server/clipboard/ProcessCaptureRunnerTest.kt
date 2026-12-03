package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Assume

/**
 * The runner's own limits, with harmless POSIX tools only (`printf`, `sleep`, `false`, `yes`):
 * nothing here touches the clipboard or any other app.
 */
class ProcessCaptureRunnerTest {
    @Test
    fun `returns the helper's stdout and passes the command's environment`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val runner = ProcessCaptureRunner(timeoutMs = 5_000)
        val out = runner.run(Command("/bin/sh", listOf("-c", "printf '{\"text\":\"%s\"}' \"\$MD_X\""), mapOf("MD_X" to "hi")))
        assertEquals("{\"text\":\"hi\"}", out)
    }

    @Test
    fun `a helper that never ends is killed at the deadline instead of blocking the poll`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val runner = ProcessCaptureRunner(timeoutMs = 300)
        val started = System.nanoTime()
        val error = assertFailsWith<IOException> { runner.run(Command("/bin/sleep", listOf("30"))) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals("clipboard helper timed out", error.message)
        assertTrue(elapsedMs < 5_000, "took $elapsedMs ms")
    }

    @Test
    fun `a helper that keeps stdout open after printing still times out`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val runner = ProcessCaptureRunner(timeoutMs = 300)
        val started = System.nanoTime()
        assertFailsWith<IOException> { runner.run(Command("/bin/sh", listOf("-c", "printf '{}'; exec /bin/sleep 30"))) }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    @Test
    fun `a failing helper throws`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val error = assertFailsWith<IOException> { ProcessCaptureRunner().run(Command("/usr/bin/false", emptyList())) }
        assertTrue(error.message!!.startsWith("clipboard helper exited with"))
    }

    @Test
    fun `endless output is cut off at the cap and the helper killed`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val runner = ProcessCaptureRunner(timeoutMs = 5_000, maxOutput = 1024)
        val error = assertFailsWith<IOException> { runner.run(Command("/usr/bin/yes", emptyList())) }
        assertEquals("clipboard helper output too large", error.message)
    }
}
