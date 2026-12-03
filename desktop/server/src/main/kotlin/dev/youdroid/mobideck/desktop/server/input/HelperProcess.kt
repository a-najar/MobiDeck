package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** The process to start for a helper: argv only, plus extra environment variables. */
data class SpawnSpec(val file: String, val args: List<String>, val env: Map<String, String> = emptyMap())

/** What a running helper child reports back. Called from any thread. */
interface HelperEvents {
    fun onStdout(chunk: String)

    fun onExit()
}

/** The parts of a child process the driver uses. */
interface HelperChild {
    /** Writes one line plus `\n`; throws [IOException] when the pipe is broken (EPIPE). */
    fun writeLine(line: String)

    /** Ends stdin (the helper releases held buttons and exits); kills it if it is still alive after a grace period. */
    fun endInput()

    fun kill()
}

/** Starts a helper child; throws when it can't be started. Tests inject a fake. */
fun interface HelperSpawner {
    fun spawn(spec: SpawnSpec, events: HelperEvents): HelperChild
}

/**
 * Drives one long-lived helper process over a line protocol. Reference:
 * desktop-companion/src/remote-input/helper-process.ts.
 *
 * - Commands go to stdin; the helper answers each with exactly one line, in order, so replies are
 *   matched to commands FIFO. The line is written before [send] first suspends, so call order is
 *   event order.
 * - Started lazily on the first command, restarted on the next command after it exits.
 * - A command with no reply within [replyTimeoutMs] fails and the helper is killed (a wedged
 *   helper would otherwise hold every later command).
 * - After [maxRestarts] starts within [restartWindowMs] it stops respawning for that window, so a
 *   helper that can't start doesn't fork-bomb at 120/s.
 */
class HelperProcess(
    private val spec: SpawnSpec,
    private val spawner: HelperSpawner = SystemHelperSpawner,
    private val replyTimeoutMs: Long = DEFAULT_REPLY_TIMEOUT_MS,
    private val maxRestarts: Int = DEFAULT_MAX_RESTARTS,
    private val restartWindowMs: Long = DEFAULT_RESTART_WINDOW_MS,
    private val clock: Clock = SystemClock,
) {
    private val lock = Any()
    private var child: HelperChild? = null
    private val buffer = StringBuilder()
    private val pending = ArrayDeque<CompletableDeferred<HelperReply>>()
    private val starts = ArrayDeque<Long>()

    /** [gate] is asked under the lock, just before a helper is started or the line is written. */
    suspend fun send(line: String, gate: () -> SendGate = { SendGate.Send }): HelperReply {
        if ('\n' in line || '\r' in line) return HelperReply.Error("bad command")
        val reply = CompletableDeferred<HelperReply>()
        val target = synchronized(lock) {
            when (gate()) {
                SendGate.Send -> Unit
                SendGate.OnlyToRunningHelper -> if (child == null) return HelperReply.Ok("")
                SendGate.Refuse -> return HelperReply.Refused
            }
            if (pending.size >= MAX_PENDING) return HelperReply.Error("Remote input is busy")
            val running = child ?: start().also { child = it } ?: return HelperReply.Error(HELPER_UNAVAILABLE)
            pending.addLast(reply)
            try {
                running.writeLine(line)
            } catch (_: IOException) {
                detach(running)
            }
            running
        }
        return withTimeoutOrNull(replyTimeoutMs) { reply.await() } ?: timedOut(reply, target)
    }

    /**
     * Ends stdin (the helper releases held buttons itself) and fails anything pending. A deliberate
     * close also resets the restart budget: the next command starts a fresh helper, as the reference
     * creates a new helper process when remote input is switched on again.
     */
    fun close() {
        val target = synchronized(lock) {
            val running = child
            child = null
            buffer.clear()
            starts.clear()
            failAll("Remote input stopped")
            running
        } ?: return
        try {
            target.endInput()
        } catch (_: IOException) {
            target.kill()
        }
    }

    private fun timedOut(reply: CompletableDeferred<HelperReply>, target: HelperChild): HelperReply = synchronized(lock) {
        if (reply.isCompleted) return reply.getCompleted()
        pending.remove(reply)
        // Replies are FIFO; after a lost one the rest can't be trusted. Start fresh.
        if (child === target) {
            target.kill()
            detach(target)
        }
        HelperReply.Error("Remote input helper did not answer")
    }

    private fun start(): HelperChild? {
        val now = clock.nowMillis()
        while (starts.isNotEmpty() && now - starts.first() > restartWindowMs) starts.removeFirst()
        if (starts.size >= maxRestarts) return null
        starts.addLast(now)
        val events = ChildEvents()
        val spawned = try {
            spawner.spawn(spec, events)
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        events.self = spawned
        return spawned
    }

    private fun detach(dead: HelperChild) {
        if (child !== dead) return
        child = null
        buffer.clear()
        failAll("Remote input helper stopped")
    }

    private fun failAll(message: String) {
        while (pending.isNotEmpty()) pending.removeFirst().complete(HelperReply.Error(message))
    }

    private inner class ChildEvents : HelperEvents {
        @Volatile var self: HelperChild? = null

        override fun onStdout(chunk: String) = synchronized(lock) {
            if (child !== self || self == null) return
            buffer.append(chunk)
            while (true) {
                val newline = buffer.indexOf("\n")
                if (newline < 0) break
                val line = buffer.substring(0, newline)
                buffer.deleteRange(0, newline + 1)
                // e.g. the script's own trailing output after stdin closed
                val next = pending.removeFirstOrNull() ?: continue
                next.complete(InputCommands.parseReply(line))
            }
        }

        override fun onExit() = synchronized(lock) {
            self?.let(::detach)
            Unit
        }
    }

    companion object {
        const val HELPER_UNAVAILABLE = "Remote input helper could not start on this computer"
        const val DEFAULT_REPLY_TIMEOUT_MS = 3_000L
        const val DEFAULT_MAX_RESTARTS = 3
        const val DEFAULT_RESTART_WINDOW_MS = 30_000L
        private const val MAX_PENDING = 512
    }
}

/** Real children: [ProcessBuilder] (argv only), stdout read on a daemon thread, stderr discarded. */
object SystemHelperSpawner : HelperSpawner {
    private const val CLOSE_GRACE_MS = 2_000L
    private const val READ_BUFFER = 4096

    override fun spawn(spec: SpawnSpec, events: HelperEvents): HelperChild {
        val process = ProcessBuilder(listOf(spec.file) + spec.args)
            .apply { environment().putAll(spec.env) }
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        Thread({ pump(process, events) }, "mobideck-input-helper").apply { isDaemon = true }.start()
        return ProcessChild(process)
    }

    private fun pump(process: Process, events: HelperEvents) {
        try {
            process.inputStream.reader(Charsets.UTF_8).use { reader ->
                val chunk = CharArray(READ_BUFFER)
                while (true) {
                    val read = reader.read(chunk)
                    if (read < 0) break
                    events.onStdout(String(chunk, 0, read))
                }
            }
        } catch (_: IOException) {
            // The pipe closed with the process; onExit follows.
        }
        process.onExit().thenRun { events.onExit() }
    }

    private class ProcessChild(private val process: Process) : HelperChild {
        private val stdin = process.outputStream.writer(Charsets.UTF_8)

        override fun writeLine(line: String) {
            synchronized(stdin) {
                stdin.write(line)
                stdin.write("\n")
                stdin.flush()
            }
        }

        override fun endInput() {
            synchronized(stdin) { stdin.close() }
            // Normally it exits at EOF; make sure a wedged one doesn't outlive us.
            process.onExit().orTimeout(CLOSE_GRACE_MS, java.util.concurrent.TimeUnit.MILLISECONDS).exceptionally {
                process.destroyForcibly()
                null
            }
        }

        override fun kill() {
            process.destroyForcibly()
        }
    }
}
