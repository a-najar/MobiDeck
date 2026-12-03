package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.MacCommands
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.osascript
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// v1.4 toggle builtins: what a press does and, where the computer lets us, the real state. Port of
// desktop-companion/src/live/toggles.ts and the state half of live/meeting.ts.
//
//   mute          mac: read / flip "output muted" (AppleScript volume settings)
//                 win: the mute media key; state not readable (a stateless key)
//   micMute       mac: input volume 0 = muted; a press sets 0 or restores the last level
//   keepAwake     mac: the caffeinate process marked by MAC_KEEP_AWAKE_ARGS
//   doNotDisturb  mac: Focus state from ~/Library/DoNotDisturb/DB/Assertions.json when readable
//                 (macOS may need Full Disk Access); macOS has no public way to switch it
//   meeting*      the meeting action's shortcut; Zoom's Meeting menu (if readable) for the state
//
// Every OS access goes through the injected OutputRunner / ToggleActions / file reader.

/**
 * One builtin toggle. [read] is the real state (null = can't tell right now); a null [read] means it
 * is never readable, so the key stays unlit. [press] flips it, told the last state read.
 */
class ToggleBackend(
    val read: (suspend () -> Boolean?)? = null,
    val press: suspend (current: Boolean?) -> PressOutcome,
)

/** How toggle presses run: a profile-style action (built by the reference builder) or raw commands. */
interface ToggleActions {
    suspend fun runAction(action: JsonObject): PressOutcome

    suspend fun runCommands(commands: List<Command>): PressOutcome

    companion object {
        /** Builds with [builder], runs with [runner] (a dry-run runner only logs). */
        fun of(builder: CommandBuilder, runner: ActionRunner, platform: Platform) = object : ToggleActions {
            override suspend fun runAction(action: JsonObject): PressOutcome = when (val built = builder.build(action, platform)) {
                is BuildResult.Unavailable -> PressOutcome(ok = false, message = built.message)
                is BuildResult.Ok -> runCommands(built.commands)
            }

            override suspend fun runCommands(commands: List<Command>): PressOutcome =
                runner.run(commands).let { PressOutcome(it.ok, it.message) }
        }
    }
}

const val MAC_KEEP_AWAKE_ARGS = "-dimsu -t 43200"

/** The catalogue's keep-awake script (action-catalog.ts `MAC_KEEP_AWAKE`): stops the marked caffeinate, or starts it. */
const val MAC_KEEP_AWAKE = "if /usr/bin/pkill -f -x '/usr/bin/caffeinate $MAC_KEEP_AWAKE_ARGS'; then :; " +
    "else /usr/bin/nohup /usr/bin/caffeinate $MAC_KEEP_AWAKE_ARGS >/dev/null 2>&1 & fi"

const val DEFAULT_MIC_LEVEL = 75
const val FOCUS_NOT_SWITCHABLE = "Turn Focus on or off on the computer; MobiDeck can show it but not change it"
val MAC_SET_INPUT_VOLUME: List<String> = MacCommands.ENV_PRELUDE + "set volume input volume ((mdEnv(\"MD_VALUE\")) as integer)"

private const val VOLUME_CACHE_MS = 500L

private fun action(vararg fields: Pair<String, String>) = JsonObject(fields.associate { (k, v) -> k to JsonPrimitive(v) })

/** The builtins this computer supports (live/toggles.ts `systemToggleBackends`). */
fun systemToggleBackends(
    platform: Platform,
    run: OutputRunner,
    actions: ToggleActions,
    home: Path,
    readText: suspend (Path) -> String = { path -> withContext(Dispatchers.IO) { Files.readString(path) } },
    now: () -> Long = System::currentTimeMillis,
): Map<ToggleBuiltinId, ToggleBackend> {
    val mute = action("type" to "media", "command" to "mute")
    if (platform == Platform.Windows) return mapOf(ToggleBuiltinId.Mute to ToggleBackend(press = { actions.runAction(mute) }))
    if (platform != Platform.Mac) return emptyMap()

    // `get volume settings` is cheap, but mute and mic keys refresh together: share one read.
    val volumeRead = SharedRead(VOLUME_CACHE_MS, now) {
        val out = run.run(osascript(listOf("get volume settings")))
        if (out.code == 0) parseVolumeSettings(out.stdout) else null
    }
    suspend fun volume(): VolumeSettings? = volumeRead.get()
    val lastMicLevel = AtomicInteger(DEFAULT_MIC_LEVEL)
    val focusFile = home.resolve("Library").resolve("DoNotDisturb").resolve("DB").resolve("Assertions.json")

    return mapOf(
        ToggleBuiltinId.Mute to ToggleBackend(
            read = { volume()?.outputMuted },
            press = { actions.runAction(mute).also { volumeRead.invalidate() } },
        ),
        ToggleBuiltinId.MicMute to ToggleBackend(
            read = {
                volume()?.inputVolume?.let { input ->
                    if (input > 0) lastMicLevel.set(input)
                    input == 0
                }
            },
            press = { current ->
                val target = if (current == true) lastMicLevel.get() else 0
                actions.runCommands(listOf(osascript(MAC_SET_INPUT_VOLUME, mapOf("MD_VALUE" to target.toString())))).also { volumeRead.invalidate() }
            },
        ),
        ToggleBuiltinId.KeepAwake to ToggleBackend(
            read = {
                // pgrep: 0 = found, 1 = none; anything else = couldn't tell.
                when (run.run(Command("/usr/bin/pgrep", listOf("-f", "-x", "/usr/bin/caffeinate $MAC_KEEP_AWAKE_ARGS"))).code) {
                    0 -> true
                    1 -> false
                    else -> null
                }
            },
            press = { actions.runAction(action("type" to "shell", "command" to MAC_KEEP_AWAKE)) },
        ),
        ToggleBuiltinId.DoNotDisturb to ToggleBackend(
            read = {
                try {
                    parseFocusAssertions(readText(focusFile))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // not readable without Full Disk Access: a stateless key
                }
            },
            press = { PressOutcome(ok = false, message = FOCUS_NOT_SWITCHABLE) },
        ),
    )
}

/** Meeting builtins (live/meeting.ts `meetingToggleBackends`): the auto shortcut on press, the [state] reader's field for the state. */
fun meetingToggleBackends(actions: ToggleActions, state: MeetingStateReader?): Map<ToggleBuiltinId, ToggleBackend> {
    fun backend(command: String, field: (MeetingState) -> Boolean?) = ToggleBackend(
        read = state?.let { reader -> { reader.read()?.let(field) } },
        press = { actions.runAction(action("type" to "meeting", "command" to command)) },
    )
    return mapOf(
        ToggleBuiltinId.MeetingMute to backend("toggleMute") { it.muted },
        ToggleBuiltinId.MeetingCamera to backend("toggleVideo") { it.cameraOn },
        ToggleBuiltinId.MeetingHand to backend("raiseHand") { it.handRaised },
    )
}

/**
 * One read shared by every caller for [maxAgeMs] from when it started, in flight or done, like the
 * reference's cached `volumeRead` Promise (toggles.ts): readers running in parallel on the JVM share
 * one process. [invalidate] drops it, and a read already in flight then never becomes the cached one,
 * so a press is never followed by the state from before it. A read that throws gives its waiters null
 * ("can't tell") and is not cached.
 */
internal class SharedRead<T : Any>(
    private val maxAgeMs: Long,
    private val now: () -> Long,
    private val read: suspend () -> T?,
) {
    private class Entry<T>(val startedAt: Long, val value: CompletableDeferred<T?>)

    private val lock = Any()
    private var entry: Entry<T>? = null

    suspend fun get(): T? {
        val at = now()
        var mine: Entry<T>? = null
        val shared = synchronized(lock) {
            entry?.takeIf { at - it.startedAt <= maxAgeMs } ?: Entry<T>(at, CompletableDeferred()).also {
                entry = it
                mine = it
            }
        }
        val owned = mine ?: return shared.value.await()
        try {
            owned.value.complete(read())
        } catch (e: Throwable) {
            synchronized(lock) { if (entry === owned) entry = null }
            owned.value.complete(null)
            throw e
        }
        return owned.value.await()
    }

    fun invalidate() = synchronized(lock) { entry = null }
}
