package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

// Phase 7 FOUNDATION: the one process edge the Windows readers / setters (PowerShell, netsh, reg)
// share. Argv only — never `cmd /c`, never a string-built command line. Tests use
// `ScriptedWindowsProcess` (testFixtures, WindowsFakes.kt); nothing here is Windows-only, so the
// real implementation is also exercised on macOS with ordinary executables.

/** One short process to run and wait for. */
data class ProcessRequest(
    val command: Command,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    /** Written to stdin (UTF-8), then stdin is closed; null closes it at once. */
    val stdin: String? = null,
    /** stdout / stderr beyond this are cut (the process keeps running until it exits or times out). */
    val maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 10_000L
        const val DEFAULT_MAX_OUTPUT_BYTES = 256 * 1024
    }
}

/** How a [ProcessRequest] ended. */
data class ProcessResult(
    /** The exit code; null when the process did not start or was killed after the timeout. */
    val exitCode: Int?,
    val stdout: String = "",
    val stderr: String = "",
    val timedOut: Boolean = false,
    /** The executable could not be started (missing, not allowed). */
    val notStarted: Boolean = false,
) {
    val ok: Boolean get() = exitCode == 0

    companion object {
        val NOT_STARTED = ProcessResult(exitCode = null, notStarted = true)

        fun succeeded(stdout: String = "") = ProcessResult(exitCode = 0, stdout = stdout)

        fun failed(exitCode: Int = 1, stderr: String = "") = ProcessResult(exitCode = exitCode, stderr = stderr)
    }
}

/** Starts one process (argv only, no shell), waits for it and collects its output. Suspends off the caller's thread. */
fun interface WindowsProcess {
    suspend fun run(request: ProcessRequest): ProcessResult
}

/** [ProcessBuilder]: inherits the environment plus [Command.env]; stdout and stderr drained on daemon threads. */
object SystemWindowsProcess : WindowsProcess {
    override suspend fun run(request: ProcessRequest): ProcessResult = runInterruptible(Dispatchers.IO) {
        val command = request.command
        val process = try {
            ProcessBuilder(listOf(command.file) + command.args).apply { environment().putAll(command.env) }.start()
        } catch (_: IOException) {
            return@runInterruptible ProcessResult.NOT_STARTED
        }
        try {
            val stdout = Drain(process.inputStream, request.maxOutputBytes).apply { start() }
            val stderr = Drain(process.errorStream, request.maxOutputBytes).apply { start() }
            runCatching { process.outputStream.use { out -> request.stdin?.let { out.write(it.toByteArray(Charsets.UTF_8)) } } }
            if (!process.waitFor(request.timeoutMs, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                ProcessResult(exitCode = null, stdout = stdout.text(), stderr = stderr.text(), timedOut = true)
            } else {
                ProcessResult(exitCode = process.exitValue(), stdout = stdout.text(), stderr = stderr.text())
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private class Drain(private val stream: java.io.InputStream, private val maxBytes: Int) : Thread("mobideck-windows-process") {
        private val buffer = java.io.ByteArrayOutputStream()

        init {
            isDaemon = true
        }

        override fun run() {
            stream.use { input ->
                val chunk = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = try {
                        input.read(chunk)
                    } catch (_: IOException) {
                        -1
                    }
                    if (read < 0) break
                    synchronized(buffer) { if (buffer.size() < maxBytes) buffer.write(chunk, 0, minOf(read, maxBytes - buffer.size())) }
                }
            }
        }

        fun text(): String {
            join(JOIN_MS)
            return synchronized(buffer) { buffer.toString(Charsets.UTF_8) }
        }

        private companion object {
            const val BUFFER_SIZE = 8192
            const val JOIN_MS = 500L
        }
    }
}

/**
 * Runs [PowerShellScript]s through a [WindowsProcess] ([PowerShell.command]: `-NoProfile
 * -NonInteractive -ExecutionPolicy Bypass [-STA] -EncodedCommand …`).
 */
class PowerShellRunner(private val process: WindowsProcess = SystemWindowsProcess) {
    suspend fun run(
        script: PowerShellScript,
        env: Map<String, String> = emptyMap(),
        sta: Boolean = false,
        timeoutMs: Long = ProcessRequest.DEFAULT_TIMEOUT_MS,
        stdin: String? = null,
    ): ProcessResult = process.run(ProcessRequest(PowerShell.command(script, env, sta), timeoutMs, stdin))
}
