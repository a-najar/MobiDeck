package dev.youdroid.mobideck.desktop.server.actions

import dev.youdroid.mobideck.desktop.server.windows.PowerShellErrors
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

/** How one started process ended. */
sealed interface ProcessOutcome {
    data object Succeeded : ProcessOutcome

    data class Failed(val stderr: String) : ProcessOutcome

    /** The executable does not exist (`ENOENT`). */
    data object NotFound : ProcessOutcome

    /** Killed after the timeout. */
    data class TimedOut(val stderr: String) : ProcessOutcome
}

/** Starts one process (argv only, no shell) and waits for it. The OS edge of [ProcessActionRunner]. */
fun interface ProcessLauncher {
    suspend fun launch(command: Command, timeoutMs: Long): ProcessOutcome
}

/**
 * Runs commands in order, stopping at the first failure. Reference: `createProcessExecutor` in
 * desktop-companion/src/actions/executor.ts — argv only (the only shell ever started is one an
 * explicit `shell` action names), `delayBeforeMs` honoured, a 15 s timeout per command, stderr
 * mapped to a short message and Accessibility refusals flagged.
 *
 * [responsibleApp] is the app macOS attributes our keystrokes to ([ResponsibleApp]); the
 * Accessibility hint names it.
 */
class ProcessActionRunner(
    responsibleApp: () -> String? = { null },
    private val launcher: ProcessLauncher = SystemProcessLauncher,
    private val timeoutMs: Long = COMMAND_TIMEOUT_MS,
) : ActionRunner {
    // Lazy: the provider may walk the process tree (D6); it is asked at the first failure at the latest.
    private val hint by lazy { ActionFailures.accessibilityHint(responsibleApp()) }

    override suspend fun run(commands: List<Command>): ExecutionResult {
        for (command in commands) {
            if (command.delayBeforeMs > 0) delay(command.delayBeforeMs)
            val outcome = launcher.launch(command, timeoutMs)
            if (outcome != ProcessOutcome.Succeeded) {
                val message = ActionFailures.describe(outcome, hint)
                return ExecutionResult(ok = false, message = message, accessibilityBlocked = message == hint)
            }
        }
        return ExecutionResult(ok = true)
    }

    companion object {
        const val COMMAND_TIMEOUT_MS = 15_000L
    }
}

/** Dry run: logs what would run (through [log]) and succeeds without starting anything. */
class DryRunActionRunner(private val log: (String) -> Unit = {}) : ActionRunner {
    override suspend fun run(commands: List<Command>): ExecutionResult {
        commands.forEach { command ->
            // Env values may hold typed text; only their names are logged.
            log("dry run: ${command.file} ${command.args.size} args, env ${command.env.keys.sorted()}, after ${command.delayBeforeMs} ms")
        }
        return ExecutionResult(ok = true)
    }
}

/** [ProcessBuilder] launcher: inherits the environment plus [Command.env], discards stdout. */
object SystemProcessLauncher : ProcessLauncher {
    private const val MAX_STDERR_BYTES = 256 * 1024

    override suspend fun launch(command: Command, timeoutMs: Long): ProcessOutcome = runInterruptible(Dispatchers.IO) {
        val process = try {
            ProcessBuilder(listOf(command.file) + command.args)
                .apply { environment().putAll(command.env) }
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectInput(ProcessBuilder.Redirect.PIPE)
                .start()
        } catch (_: IOException) {
            return@runInterruptible ProcessOutcome.NotFound
        }
        process.outputStream.close()
        try {
            val stderr = StderrCollector(process, MAX_STDERR_BYTES).apply { start() }
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                ProcessOutcome.TimedOut(stderr.text())
            } else if (process.exitValue() == 0) {
                ProcessOutcome.Succeeded
            } else {
                ProcessOutcome.Failed(stderr.text())
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    /** Drains stderr on its own thread so a chatty process can't block on a full pipe. */
    private class StderrCollector(private val process: Process, private val maxBytes: Int) : Thread("mobideck-stderr") {
        private val buffer = java.io.ByteArrayOutputStream()

        init {
            isDaemon = true
        }

        override fun run() {
            process.errorStream.use { stream ->
                val chunk = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = try {
                        stream.read(chunk)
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

/** Failure texts for the phone. Reference: `describeFailure` / `accessibilityHint` in executor.ts. */
object ActionFailures {
    private const val MAX_APP_NAME_IN_HINT = 40
    private const val SETTINGS = "System Settings > Privacy & Security > Accessibility"
    private val ACCESSIBILITY_ERROR = Regex("assistive access|-1719|-25211|not allowed to send keystrokes", RegexOption.IGNORE_CASE)

    /**
     * macOS grants Accessibility to the *responsible* app — the one that launched this process
     * (Terminal, an IDE, or MobiDeck.app) — and only reads the grant when that app starts. So the
     * hint names that app and asks to quit and reopen *it*.
     */
    fun accessibilityHint(responsibleApp: String? = null): String {
        if (responsibleApp == null) {
            return "macOS blocked the keystroke. Allow the app that started MobiDeck (your terminal) in $SETTINGS, then quit and reopen that app."
        }
        val app = responsibleApp.take(MAX_APP_NAME_IN_HINT)
        return "macOS blocked the keystroke. Allow \"$app\" in $SETTINGS, then quit and reopen $app."
    }

    fun isAccessibilityError(stderr: String): Boolean = ACCESSIBILITY_ERROR.containsMatchIn(stderr)

    /** Maps a failed process to something a phone user can act on. */
    fun describe(outcome: ProcessOutcome, hint: String = accessibilityHint()): String {
        val raw = when (outcome) {
            is ProcessOutcome.Failed -> outcome.stderr
            is ProcessOutcome.TimedOut -> outcome.stderr
            else -> ""
        }
        // Windows PowerShell 5.1 under -EncodedCommand writes errors as CLIXML (phase 7 review).
        val stderr = PowerShellErrors.readable(raw)
        // -1719 / -25211 / "assistive access": System Events refused because Accessibility isn't granted.
        if (isAccessibilityError(stderr)) return hint
        return when (outcome) {
            ProcessOutcome.NotFound -> "Required system tool not found on this computer"
            is ProcessOutcome.TimedOut -> "Action timed out"
            else -> stderr.trim().lineSequence().firstOrNull()?.takeIf { it.isNotEmpty() }?.let { "Action failed: ${it.trimEnd('\r')}" } ?: "Action failed"
        }
    }
}
