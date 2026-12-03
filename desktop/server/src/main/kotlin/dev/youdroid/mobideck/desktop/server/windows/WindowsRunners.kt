package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.ProcessLauncher
import dev.youdroid.mobideck.desktop.server.actions.ProcessOutcome
import dev.youdroid.mobideck.desktop.server.clipboard.CaptureRunner
import dev.youdroid.mobideck.desktop.server.clipboard.ProcessCaptureRunner
import dev.youdroid.mobideck.desktop.server.live.OutputResult
import dev.youdroid.mobideck.desktop.server.live.OutputRunner
import dev.youdroid.mobideck.desktop.server.live.ProcessOutputRunner
import java.io.IOException
import kotlinx.coroutines.runBlocking

// Phase 7 (WIN-EDGES): the existing one-shot process seams (actions / setters / image conversion,
// live readers, the clipboard history reader) over the one Windows process edge, [WindowsProcess].
// Each keeps the contract of the implementation it replaces (timeouts, output caps, how failures
// read), so the shared services above them behave exactly as on macOS. Tests: ScriptedWindowsProcess.

/** [ProcessLauncher] (ProcessActionRunner, ProcessImageLoader) over [process]: argv only, stdin closed at once. */
class WindowsProcessLauncher(private val process: WindowsProcess = SystemWindowsProcess) : ProcessLauncher {
    override suspend fun launch(command: Command, timeoutMs: Long): ProcessOutcome {
        val result = process.run(ProcessRequest(command, timeoutMs))
        return when {
            result.notStarted -> ProcessOutcome.NotFound
            result.timedOut -> ProcessOutcome.TimedOut(result.stderr)
            result.ok -> ProcessOutcome.Succeeded
            else -> ProcessOutcome.Failed(result.stderr)
        }
    }
}

/** [OutputRunner] (live readers: Outlook unread) over [process]; code -1 when it could not start or timed out. */
class WindowsOutputRunner(
    private val process: WindowsProcess = SystemWindowsProcess,
    private val timeoutMs: Long = ProcessOutputRunner.READ_TIMEOUT_MS,
) : OutputRunner {
    override suspend fun run(command: Command): OutputResult {
        val result = process.run(ProcessRequest(command, timeoutMs, maxOutputBytes = MAX_STDOUT_BYTES))
        return OutputResult(result.exitCode ?: -1, result.stdout)
    }

    private companion object {
        const val MAX_STDOUT_BYTES = 256 * 1024
    }
}

/**
 * [CaptureRunner] (the clipboard history reader) over [process]: a 5 s deadline, at most 64 KiB of
 * output, and any failure throws, as [ProcessCaptureRunner]. Blocking by contract: OsClipboardReader
 * calls it on its IO dispatcher.
 */
class WindowsCaptureRunner(
    private val process: WindowsProcess = SystemWindowsProcess,
    private val timeoutMs: Long = ProcessCaptureRunner.RUN_TIMEOUT_MS,
    private val maxOutput: Int = ProcessCaptureRunner.MAX_OUTPUT,
) : CaptureRunner {
    override fun run(command: Command): String {
        // One byte over the cap tells "exactly the cap" from "too large".
        val result = runBlocking { process.run(ProcessRequest(command, timeoutMs, maxOutputBytes = maxOutput + 1)) }
        when {
            result.notStarted -> throw IOException("clipboard helper could not start")
            result.timedOut -> throw IOException("clipboard helper timed out")
            result.stdout.toByteArray(Charsets.UTF_8).size > maxOutput -> throw IOException("clipboard helper output too large")
            !result.ok -> throw IOException("clipboard helper exited with ${result.exitCode}")
        }
        return result.stdout
    }
}
