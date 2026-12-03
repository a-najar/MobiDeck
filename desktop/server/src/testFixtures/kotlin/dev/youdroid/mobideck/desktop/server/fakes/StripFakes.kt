package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.follow.FrontmostApp
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.strip.EMPTY_STRIP
import dev.youdroid.mobideck.desktop.server.strip.LevelControl
import dev.youdroid.mobideck.desktop.server.strip.LevelsReading
import dev.youdroid.mobideck.desktop.server.strip.LineProcess
import dev.youdroid.mobideck.desktop.server.strip.LineSpawner
import dev.youdroid.mobideck.desktop.server.strip.RegionSource
import dev.youdroid.mobideck.desktop.server.strip.RestartTimer
import dev.youdroid.mobideck.desktop.server.strip.SliderId
import dev.youdroid.mobideck.desktop.server.strip.SliderSpec
import dev.youdroid.mobideck.desktop.server.strip.StripApi
import dev.youdroid.mobideck.desktop.server.strip.StripPreview
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

// Phase 3 STRIP-FOLLOW owns this file.

/**
 * Dry-run [LevelControl]: never changes the real volume or brightness. Records every [apply] in
 * [applied] (and with the value it started from in [applies]); [emit] plays a monitor reading. By
 * default absolute sliders that echo the target. Set [gate] to hold an apply "in flight", [failure]
 * to make applies throw.
 */
class RecordingLevelControl(
    override val sliders: List<SliderSpec> = listOf(SliderSpec(SliderId.Brightness, step = 0.01), SliderSpec(SliderId.Volume, step = 0.01)),
) : LevelControl {
    data class Apply(val id: SliderId, val target: Double, val current: Double)

    val applied: MutableList<Pair<SliderId, Double>> = Collections.synchronizedList(mutableListOf())
    val applies: MutableList<Apply> = Collections.synchronizedList(mutableListOf())

    /** What [apply] echoes; defaults to the target. */
    var echo: (SliderId, Double, Double) -> Double = { _, target, _ -> target }

    /** While set, [apply] waits for it after recording. */
    @Volatile var gate: CompletableDeferred<Unit>? = null

    /** When set, [apply] throws with this message (after recording). */
    @Volatile var failure: String? = null

    var starts = 0
        private set
    var stops = 0
        private set

    @Volatile private var listener: ((LevelsReading) -> Unit)? = null

    val watching: Boolean get() = listener != null

    override fun start(onReading: (LevelsReading) -> Unit) {
        starts++
        listener = onReading
    }

    override fun stop() {
        stops++
        listener = null
    }

    override suspend fun apply(id: SliderId, target: Double, current: Double): Double {
        applied += id to target
        applies += Apply(id, target, current)
        gate?.await()
        failure?.let { throw IllegalStateException(it) }
        return echo(id, target, current)
    }

    /** A monitor line; ignored while not started (like a stopped helper). */
    fun emit(reading: LevelsReading) {
        listener?.invoke(reading)
    }
}

/** A [FrontmostApp] switched by hand with [bringToFront]; never spawns a helper. */
class FakeFrontmostApp : FrontmostApp {
    var starts = 0
        private set
    var stops = 0
        private set
    @Volatile private var listener: ((FrontmostAppInfo) -> Unit)? = null
    private var last: FrontmostAppInfo? = null

    val watching: Boolean get() = listener != null

    override fun start(onChange: (FrontmostAppInfo) -> Unit) {
        starts++
        listener = onChange
    }

    override fun stop() {
        stops++
        listener = null
    }

    /** Reports [app] as frontmost (skipped when it is already the last one reported, as the helper does). */
    fun bringToFront(app: FrontmostAppInfo) {
        val current = listener ?: return
        if (app == last) return
        last = app
        current(app)
    }

    fun bringToFront(name: String, bundleId: String? = null) = bringToFront(FrontmostAppInfo(name, bundleId))

    /** Delivers [app] while started, even when it repeats (the reference's `FakeFrontmost.emit`). */
    fun emit(app: FrontmostAppInfo) {
        last = app
        listener?.invoke(app)
    }
}

/** A helper process started by [FakeLineSpawner]: feed it [line]s, end it with [exit]. */
class FakeLineProcess(val command: Command, private val onLine: (String) -> Unit, private val onExit: (String) -> Unit) : LineProcess {
    @Volatile var killed = false
        private set

    override fun kill() {
        killed = true
    }

    fun line(text: String) = onLine(text)

    fun exit(reason: String = "exited with 1") = onExit(reason)
}

/** Records every spawn in [procs]; never starts a process. */
class FakeLineSpawner : LineSpawner {
    val procs: MutableList<FakeLineProcess> = Collections.synchronizedList(mutableListOf())

    override fun spawn(command: Command, onLine: (String) -> Unit, onExit: (String) -> Unit): LineProcess =
        FakeLineProcess(command, onLine, onExit).also { procs += it }
}

/** A [RestartTimer] that runs tasks only when the test says so ([runDue]); [delays] records what was asked. */
class ManualRestartTimer : RestartTimer {
    private class Task(val delayMs: Long, val run: () -> Unit) {
        var cancelled = false
    }

    private val tasks = mutableListOf<Task>()
    val delays: List<Long> get() = synchronized(tasks) { tasks.map { it.delayMs } }
    val pending: Int get() = synchronized(tasks) { tasks.count { !it.cancelled } }

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val entry = Task(delayMs, task)
        synchronized(tasks) { tasks += entry }
        return { entry.cancelled = true }
    }

    /** Runs (and forgets) every scheduled, not cancelled task. */
    fun runDue() {
        val due = synchronized(tasks) { tasks.toList().also { tasks.clear() } }
        due.filterNot { it.cancelled }.forEach { it.run() }
    }
}

/** The window's [StripApi] with a settable [preview]; records [holds]. */
class FakeStripApi(initial: StripPreview = StripPreview(EMPTY_STRIP, RegionSource.Fallback, watching = false)) : StripApi {
    override val preview = MutableStateFlow(initial)
    val holds: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

    override fun holdPreview(active: Boolean) {
        holds += active
    }
}
