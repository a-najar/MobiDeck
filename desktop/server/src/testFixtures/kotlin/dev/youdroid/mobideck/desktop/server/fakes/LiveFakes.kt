package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateHub
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateUpdate
import dev.youdroid.mobideck.desktop.server.live.BatteryReader
import dev.youdroid.mobideck.desktop.server.live.BatteryReading
import dev.youdroid.mobideck.desktop.server.live.Cancellable
import dev.youdroid.mobideck.desktop.server.live.CpuTimes
import dev.youdroid.mobideck.desktop.server.live.CpuTimesReader
import dev.youdroid.mobideck.desktop.server.live.LiveSources
import dev.youdroid.mobideck.desktop.server.live.LiveTimer
import dev.youdroid.mobideck.desktop.server.live.MeetingState
import dev.youdroid.mobideck.desktop.server.live.MeetingStateReader
import dev.youdroid.mobideck.desktop.server.live.MemoryReader
import dev.youdroid.mobideck.desktop.server.live.MemoryReading
import dev.youdroid.mobideck.desktop.server.live.NowPlaying
import dev.youdroid.mobideck.desktop.server.live.NowPlayingReader
import dev.youdroid.mobideck.desktop.server.live.PressOutcome
import dev.youdroid.mobideck.desktop.server.live.ToggleActions
import dev.youdroid.mobideck.desktop.server.live.UnreadMailReader
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.WireKeyState
import kotlinx.serialization.json.JsonObject

// Phase 3 KEYSTATE-LIVE owns this file.

/**
 * A real, uncoalesced [KeyStateHub]: every [set] / [clearAll] broadcasts at once (one message per
 * call) and is recorded in [writes]. For services that write to the hub; the coalescing and
 * normalising hub has its own tests.
 */
class RecordingKeyStateHub : KeyStateHub {
    private val states = LinkedHashMap<String, WireKeyState>()
    private val images = HashMap<String, ByteArray>()
    private val listeners = mutableListOf<(ServerMessage.KeyState) -> Unit>()

    /** Every write, in order. */
    val writes = mutableListOf<List<KeyStateUpdate>>()
    var closed = false
        private set

    @Synchronized
    override fun set(updates: List<KeyStateUpdate>) {
        writes += updates
        for (update in updates) {
            val state = update.state
            if (state == WireKeyState(state.id)) states.remove(state.id) else states[state.id] = state
            val hash = state.image
            if (hash != null && update.imageBytes != null) images[hash] = update.imageBytes!!
        }
        val used = states.values.mapNotNull { it.image }.toSet()
        images.keys.retainAll(used)
        broadcast(updates.map { it.state })
    }

    @Synchronized
    override fun clearAll() {
        val cleared = states.keys.map { WireKeyState(it) }
        states.clear()
        images.clear()
        if (cleared.isNotEmpty()) broadcast(cleared)
    }

    @Synchronized
    override fun snapshot(keyIds: Set<String>?): List<WireKeyState> = states.values.filter { keyIds == null || it.id in keyIds }

    override fun snapshotMessages(keyIds: Set<String>?): List<ServerMessage.KeyState> {
        val all = snapshot(keyIds)
        if (all.isEmpty()) return emptyList()
        return all.chunked(KeyStateHub.MAX_KEY_STATES_PER_MESSAGE).mapIndexed { i, keys ->
            ServerMessage.KeyState(replace = i == 0, keys = keys.map(WireKeyState::toJson))
        }
    }

    @Synchronized
    override fun imageBytes(hash: String): ByteArray? = images[hash]

    @Synchronized
    override fun subscribe(listener: (ServerMessage.KeyState) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { synchronized(this) { listeners -= listener } }
    }

    @Synchronized
    override fun close() {
        closed = true
        listeners.clear()
    }

    /** The current override of [id], or null. */
    fun stateOf(id: String): WireKeyState? = snapshot(setOf(id)).firstOrNull()

    private fun broadcast(keys: List<WireKeyState>) {
        val message = ServerMessage.KeyState(keys = keys.map(WireKeyState::toJson))
        listeners.toList().forEach { it(message) }
    }
}

/**
 * A [LiveTimer] driven by hand: [advanceBy] runs every task that falls due, in time order (tasks a
 * task schedules run too when they fall inside the window). Never sleeps.
 */
class ManualLiveTimer(startMillis: Long = 0L) : LiveTimer {
    private class Task(val at: Long, val seq: Long, val run: () -> Unit) {
        var cancelled = false
    }

    private val tasks = mutableListOf<Task>()
    private var seq = 0L

    var nowMillis: Long = startMillis
        private set

    /** Tasks scheduled and not yet run or cancelled. */
    val pending: Int @Synchronized get() = tasks.count { !it.cancelled }

    /** How long until each pending task runs, soonest first (e.g. a clock key's wait for the next minute). */
    val pendingDelays: List<Long> @Synchronized get() = tasks.filter { !it.cancelled }.map { it.at - nowMillis }.sorted()

    @Synchronized
    override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
        val entry = Task(nowMillis + delayMs.coerceAtLeast(0), seq++, task)
        tasks += entry
        return Cancellable { synchronized(this) { entry.cancelled = true } }
    }

    fun advanceBy(ms: Long) {
        val end = nowMillis + ms
        while (true) {
            val next = synchronized(this) {
                tasks.removeAll { it.cancelled }
                tasks.filter { it.at <= end }.minWithOrNull(compareBy<Task>({ it.at }, { it.seq }))?.also {
                    tasks -= it
                    nowMillis = it.at
                }
            } ?: break
            next.run()
        }
        nowMillis = end
    }
}

/** Live readers with settable answers; each counts its reads. */
class FakeLiveReaders {
    var cpu = CpuTimes(idle = 0.0, total = 0.0)
    var memory: MemoryReading? = MemoryReading(total = 16L shl 30, used = 8L shl 30)
    var battery: BatteryReading? = BatteryReading(level = 0.8, pluggedIn = false, charging = false)
    var nowPlaying: NowPlaying? = null
    var artwork: ByteArray? = null
    var unreadMail: Int? = 0
    var meeting: MeetingState? = null

    val reads = mutableMapOf<String, Int>()

    private fun count(name: String) = synchronized(reads) { reads[name] = (reads[name] ?: 0) + 1 }

    fun readsOf(name: String): Int = synchronized(reads) { reads[name] ?: 0 }

    /** All readers; drop one with `copy(battery = null)` to test "Not available". */
    fun sources(): LiveSources = LiveSources(
        cpuTimes = CpuTimesReader { count("cpu"); cpu },
        memory = MemoryReader { count("memory"); memory },
        battery = BatteryReader { count("battery"); battery },
        nowPlaying = object : NowPlayingReader {
            override suspend fun read(): NowPlaying? = nowPlaying.also { count("nowPlaying") }

            override suspend fun artwork(track: NowPlaying): ByteArray? = artwork.also { count("artwork") }
        },
        unreadMail = UnreadMailReader { count("unreadMail"); unreadMail },
        meeting = MeetingStateReader { count("meeting"); meeting },
    )
}

/** Dry-run [ToggleActions]: records what a toggle press would run and answers [outcome]. */
class RecordingToggleActions(var outcome: PressOutcome = PressOutcome.OK) : ToggleActions {
    val actions = mutableListOf<JsonObject>()
    val commands = mutableListOf<List<Command>>()

    override suspend fun runAction(action: JsonObject): PressOutcome {
        actions += action
        return outcome
    }

    override suspend fun runCommands(commands: List<Command>): PressOutcome {
        this.commands += commands
        return outcome
    }
}
