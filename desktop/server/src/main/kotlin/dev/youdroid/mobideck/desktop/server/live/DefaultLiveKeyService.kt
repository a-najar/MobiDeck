package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateHub
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateUpdate
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.protocol.WireKeyState
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.serialization.json.JsonObject

/**
 * The real [LiveKeyService] (live/service.ts `createLiveKeyService`); the contract is on the
 * interface. Behaviour, as in the reference:
 * - Each live key refreshes on its own [timer] task (`live.intervalMs`, else the source's default;
 *   a clock flips exactly on the minute / second). A tick waits for its reader, so a slow reader
 *   never piles up processes.
 * - Readable builtin toggles are polled every [LiveKeyService.TOGGLE_POLL_MS] (one read per
 *   builtin, shared by its keys) and re-read right after a press and again
 *   [LiveKeyService.TOGGLE_RECHECK_MS] later. Unreadable ones are stateless (never lit). Custom
 *   on / off toggles are tracked here (start off; a failed action does not flip them).
 * - An override is pushed only when it changed. Every override this service wrote is cleared when
 *   the readers stop or the key leaves the profile. A key that is both `toggle` and `live` is a toggle.
 *
 * Readers run on [scope] (Dispatchers.Default in the companion; Unconfined in tests, where the fake
 * readers never suspend and [timer] is a `ManualLiveTimer`). State is guarded by one lock; readers
 * are called outside it, and a result that arrives after a stop or a profile change is dropped.
 */
class DefaultLiveKeyService(
    private val hub: KeyStateHub,
    private val sources: LiveSources,
    private val timer: LiveTimer,
    scope: CoroutineScope,
    /** Runs a custom toggle's `on` / `off` action (the sessions' ActionExecution); null = "Not available". */
    private val runAction: (suspend (JsonObject) -> PressOutcome)? = null,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val logger: ServerLogger = ServerLogger.SILENT,
) : LiveKeyService {
    private class LiveEntry(val id: String, val live: LiveKeyConfig)

    private class ToggleEntry(val id: String, val toggle: ToggleConfig)

    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = scope + job
    private val lock = Any()

    private var liveEntries: List<LiveEntry> = emptyList()
    private var toggleEntries: List<ToggleEntry> = emptyList()
    private val holders = mutableSetOf<String>()
    private var running = false
    private var closed = false

    /** Bumped on every start / stop / profile change: late results of an older run are dropped. */
    private var generation = 0
    private val timers = mutableSetOf<Cancellable>()

    /** id → the override last pushed (also the set of keys this service owns in the hub). */
    private val lastSent = LinkedHashMap<String, WireKeyState>()

    /** Custom toggles: state tracked here. */
    private val tracked = mutableMapOf<String, Boolean>()

    /** Builtin toggles: last state read, by builtin. */
    private val builtinState = mutableMapOf<ToggleBuiltinId, Boolean?>()

    override fun setProfile(config: ProfileConfig) = synchronized(lock) {
        val live = mutableListOf<LiveEntry>()
        val toggles = mutableListOf<ToggleEntry>()
        for (key in config.pages.flatMap { it.keys }) {
            val toggle = toggleConfigOf(key.toggle)
            if (toggle != null) {
                toggles += ToggleEntry(key.id, toggle)
            } else {
                liveConfigOf(key.live)?.let { live += LiveEntry(key.id, it) }
            }
        }
        liveEntries = live
        toggleEntries = toggles
        val custom = toggles.filter { it.toggle is ToggleConfig.Custom }.map { it.id }.toSet()
        tracked.keys.retainAll(custom)
        val ids = (live.map { it.id } + toggles.map { it.id }).toSet()
        clearOwned(lastSent.keys.filter { it !in ids })
        // Restart so each key runs with its new settings (and a changed key gets a fresh value).
        if (running) {
            running = false
            generation++
            cancelTimers()
        }
        if (shouldRun()) start()
    }

    override fun hold(reason: String, active: Boolean) = synchronized(lock) {
        if (active) holders += reason else holders -= reason
        if (shouldRun() != running) {
            if (running) stop()
            if (shouldRun()) start()
        }
    }

    override suspend fun pressToggle(key: ConfigKey): PressOutcome {
        val toggle = toggleConfigOf(key.toggle) ?: return PressOutcome(ok = false, message = NOT_A_TOGGLE)
        return when (toggle) {
            is ToggleConfig.Builtin -> pressBuiltin(toggle.builtin)
            is ToggleConfig.Custom -> pressCustom(key.id, toggle)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            if (running) stop()
            closed = true
            cancelTimers()
        }
        job.cancel()
    }

    // ---- live keys ----

    private fun tickerFor(entry: LiveEntry): suspend () -> KeyStateUpdate {
        val id = entry.id
        val live = entry.live
        return when (live.source) {
            LiveSourceId.Cpu -> sources.cpuTimes?.let { reader ->
                val sampler = CpuSampler(reader)
                suspend { cpuOverride(id, sampler.sample()) }
            } ?: { notAvailable(id) }
            LiveSourceId.Memory -> sources.memory?.let { reader -> suspend { memoryOverride(id, reader.read()) } } ?: { notAvailable(id) }
            LiveSourceId.Battery -> sources.battery?.let { reader -> suspend { batteryOverride(id, reader.read()) } } ?: { notAvailable(id) }
            LiveSourceId.Clock -> { { clockOverride(id, now(), live.format, live.seconds) } }
            LiveSourceId.NowPlaying -> {
                val source = NowPlayingSource(sources.nowPlaying)
                suspend { source.tick(id, live.artwork != false) }
            }
            LiveSourceId.UnreadMail -> {
                val reader = sources.unreadMail
                suspend { unreadMailOverride(id, reader?.read(live.app), available = reader != null) }
            }
        }
    }

    private fun nextDelay(live: LiveKeyConfig): Long = live.intervalMs
        ?: if (live.source == LiveSourceId.Clock) msUntilNextTick(now(), live.seconds == true) else LiveKeyService.DEFAULT_INTERVAL_MS.getValue(live.source)

    /** Under [lock]. */
    private fun runLive(entry: LiveEntry, gen: Int) {
        val tick = tickerFor(entry)
        fun loop() {
            scope.launch {
                if (synchronized(lock) { gen != generation }) return@launch
                val update = try {
                    tick()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("Live key \"${entry.id}\" (${entry.live.source.wire}) failed: ${e.message}")
                    notAvailable(entry.id)
                }
                synchronized(lock) {
                    if (gen != generation) return@launch
                    push(update)
                    later(nextDelay(entry.live)) { loop() }
                }
            }
        }
        loop()
    }

    // ---- toggles ----

    private suspend fun pressBuiltin(builtin: ToggleBuiltinId): PressOutcome {
        val backend = sources.toggles[builtin] ?: return PressOutcome(ok = false, message = ReferenceCommandBuilder.NOT_AVAILABLE)
        val outcome = backend.press(synchronized(lock) { builtinState[builtin] })
        if (outcome.ok && backend.read != null) {
            val gen = synchronized(lock) { generation.takeIf { running } } ?: return outcome
            refreshBuiltin(builtin, gen)
            synchronized(lock) { if (gen == generation) later(LiveKeyService.TOGGLE_RECHECK_MS) { scope.launch { refreshBuiltin(builtin, gen) } } }
        }
        return outcome
    }

    private suspend fun pressCustom(id: String, toggle: ToggleConfig.Custom): PressOutcome {
        val run = runAction ?: return PressOutcome(ok = false, message = ReferenceCommandBuilder.NOT_AVAILABLE)
        val current = synchronized(lock) { tracked[id] ?: false }
        val outcome = run(if (current) toggle.off else toggle.on)
        if (outcome.ok) {
            synchronized(lock) {
                tracked[id] = !current
                if (running) push(toggleOverride(id, toggle, !current))
            }
        }
        return outcome
    }

    /** Under [lock]. */
    private fun pushBuiltin(builtin: ToggleBuiltinId, on: Boolean?) {
        builtinState[builtin] = on
        for (entry in toggleEntries) {
            val toggle = entry.toggle
            if (toggle is ToggleConfig.Builtin && toggle.builtin == builtin) push(toggleOverride(entry.id, toggle, on))
        }
    }

    private suspend fun readBuiltin(builtin: ToggleBuiltinId): Boolean? {
        val read = sources.toggles[builtin]?.read ?: return null
        return try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Reading toggle \"${builtin.wire}\" failed: ${e.message}")
            null
        }
    }

    private suspend fun refreshBuiltin(builtin: ToggleBuiltinId, gen: Int) {
        val on = readBuiltin(builtin)
        synchronized(lock) { if (gen == generation && running) pushBuiltin(builtin, on) }
    }

    /** Under [lock]. */
    private fun runToggles(gen: Int) {
        for (entry in toggleEntries) {
            if (entry.toggle is ToggleConfig.Custom) push(toggleOverride(entry.id, entry.toggle, tracked[entry.id] ?: false))
        }
        val readable = toggleEntries.mapNotNull { (it.toggle as? ToggleConfig.Builtin)?.builtin }.distinct().filter { sources.toggles[it]?.read != null }
        if (readable.isEmpty()) return
        fun loop() {
            scope.launch {
                if (synchronized(lock) { gen != generation }) return@launch
                coroutineScope { readable.map { b -> async { refreshBuiltin(b, gen) } }.awaitAll() }
                synchronized(lock) { if (gen == generation) later(LiveKeyService.TOGGLE_POLL_MS) { loop() } }
            }
        }
        loop()
    }

    // ---- lifecycle (all under [lock]) ----

    private fun shouldRun(): Boolean = !closed && holders.isNotEmpty() && liveEntries.size + toggleEntries.size > 0

    private fun start() {
        running = true
        val gen = ++generation
        for (entry in liveEntries) runLive(entry, gen)
        runToggles(gen)
    }

    private fun stop() {
        running = false
        generation++
        cancelTimers()
        builtinState.clear()
        clearOwned(lastSent.keys.toList())
    }

    private fun push(update: KeyStateUpdate) {
        if (lastSent[update.id] == update.state) return
        lastSent[update.id] = update.state
        hub.set(listOf(update))
    }

    private fun clearOwned(ids: List<String>) {
        if (ids.isEmpty()) return
        ids.forEach(lastSent::remove)
        hub.set(ids.map(KeyStateUpdate::clear))
    }

    private fun later(delayMs: Long, task: () -> Unit) {
        lateinit var handle: Cancellable
        handle = timer.schedule(delayMs) {
            synchronized(lock) { timers -= handle }
            task()
        }
        timers += handle
    }

    private fun cancelTimers() {
        timers.forEach(Cancellable::cancel)
        timers.clear()
    }

    companion object {
        const val NOT_A_TOGGLE = "This key is not a toggle"
    }
}
