package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.actions.Command
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

// A long-running helper process that reports one JSON line per change (frontmost app, volume…).
// Port of desktop-companion/src/strip/line-process.ts. The spawner is injected, so tests feed
// lines without spawning anything.

/** A started helper. */
fun interface LineProcess {
    fun kill()
}

/** Starts [command]; calls [onLine] per stdout line and [onExit] once when it ends. Callbacks come from any thread. */
fun interface LineSpawner {
    fun spawn(command: Command, onLine: (String) -> Unit, onExit: (String) -> Unit): LineProcess
}

/** Schedules [task] after [delayMs]; the returned function cancels it. */
fun interface RestartTimer {
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
}

object HelperScripts {
    /**
     * Helper loops must end when MobiDeck does (even if it crashes), or they would run forever.
     * JXA: stop when our parent pid changes (the orphan is re-parented to launchd).
     */
    val JXA_PARENT_WATCH = """ObjC.bindFunction('getppid', ['int', []]);
var mdParent = ${'$'}.getppid();
function mdParentGone() { return ${'$'}.getppid() !== mdParent; }"""

    /** PowerShell: stop when the process named by MD_PARENT_PID is gone. */
    val POWERSHELL_PARENT_GONE = "(-not (Get-Process -Id ([int]\$env:MD_PARENT_PID) -ErrorAction SilentlyContinue))"

    const val OSASCRIPT = "/usr/bin/osascript"
    const val POWERSHELL = "powershell.exe"
    val POWERSHELL_FLAGS = listOf("-NoProfile", "-NonInteractive", "-Command")

    fun parentEnv(pid: Long = ProcessHandle.current().pid()): Map<String, String> = mapOf("MD_PARENT_PID" to pid.toString())
}

/** [ProcessBuilder] spawner: argv only, stdout read line by line on a daemon thread, stderr's last line kept for the log. */
object SystemLineSpawner : LineSpawner {
    private const val MAX_LINE = 16 * 1024
    private const val MAX_STDERR = 2_000

    override fun spawn(command: Command, onLine: (String) -> Unit, onExit: (String) -> Unit): LineProcess {
        val process = try {
            ProcessBuilder(listOf(command.file) + command.args).apply { environment().putAll(command.env) }.start()
        } catch (e: IOException) {
            onExit(e.message ?: "could not start")
            return LineProcess {}
        }
        val killed = java.util.concurrent.atomic.AtomicBoolean(false)
        val stderr = StringBuffer()
        daemon("mobideck-helper-stderr") {
            runCatching {
                process.errorStream.bufferedReader().forEachLine { line ->
                    stderr.append(line).append('\n')
                    if (stderr.length > MAX_STDERR) stderr.delete(0, stderr.length - MAX_STDERR)
                }
            }
        }
        daemon("mobideck-helper-stdout") {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    // A runaway line is dropped, not buffered forever (a reader line is already bounded by memory).
                    lines.map(String::trim).filter { it.isNotEmpty() && it.length <= MAX_LINE }.forEach(onLine)
                }
            }
            val code = runCatching { process.waitFor() }.getOrNull()
            if (!killed.get()) {
                val last = stderr.toString().trim().lines().lastOrNull()?.takeIf { it.isNotEmpty() }
                onExit("exited with $code${last?.let { ": $it" } ?: ""}")
            }
        }
        return LineProcess {
            killed.set(true)
            process.destroy()
        }
    }

    private fun daemon(name: String, body: () -> Unit) = Thread(body, name).apply { isDaemon = true }.start()
}

/** A daemon-thread [RestartTimer]. */
object SystemRestartTimer : RestartTimer {
    private val executor: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mobideck-helper-restart").apply { isDaemon = true } }
    }

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val future = executor.schedule(task, delayMs, TimeUnit.MILLISECONDS)
        return { future.cancel(false) }
    }
}

/**
 * Keeps one helper running between [start] and [stop], restarting it with backoff if it dies (first
 * after [restartMs], doubling up to 60 s; a line from the helper resets the backoff).
 */
class LineWatcher(
    private val command: Command,
    private val spawner: LineSpawner,
    private val onLine: (String) -> Unit,
    private val warn: (String) -> Unit,
    /** What this watcher is, for log lines. */
    private val name: String,
    private val restartMs: Long = DEFAULT_RESTART_MS,
    private val timer: RestartTimer = SystemRestartTimer,
) {
    private val lock = Any()
    private var process: LineProcess? = null
    private var running = false
    private var delay = restartMs
    private var cancelRestart: (() -> Unit)? = null
    /** Bumped on every launch, so callbacks of an older process are ignored. */
    private var generation = 0

    fun start(): Unit = synchronized(lock) {
        if (running) return
        running = true
        delay = restartMs
        launch()
    }

    fun stop() {
        val (proc, cancel) = synchronized(lock) {
            running = false
            generation++
            (process to cancelRestart).also {
                process = null
                cancelRestart = null
            }
        }
        cancel?.invoke()
        proc?.kill()
    }

    /** Under [lock]. */
    private fun launch() {
        cancelRestart = null
        if (!running) return
        val mine = ++generation
        process = spawner.spawn(
            command,
            { line ->
                val live = synchronized(lock) {
                    if (mine != generation) return@synchronized false
                    delay = restartMs // it works: reset the backoff
                    true
                }
                if (live) onLine(line)
            },
            { reason -> exited(mine, reason) },
        )
    }

    private fun exited(mine: Int, reason: String) {
        val wait = synchronized(lock) {
            if (mine != generation || !running) return
            process = null
            delay.also { delay = minOf(delay * 2, MAX_RESTART_MS) }
        }
        warn("$name stopped ($reason); restarting in ${Math.round(wait / 1000.0)} s.")
        val cancel = timer.schedule(wait) { synchronized(lock) { if (running) launch() } }
        synchronized(lock) { if (running) cancelRestart = cancel else cancel() }
    }

    companion object {
        const val DEFAULT_RESTART_MS = 2_000L
        const val MAX_RESTART_MS = 60_000L
    }
}
