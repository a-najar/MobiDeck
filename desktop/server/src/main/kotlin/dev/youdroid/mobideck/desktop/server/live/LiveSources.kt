package dev.youdroid.mobideck.desktop.server.live

/*
 * Readers behind the live keys (phase 3). Ports of the reader types in
 * desktop-companion/src/live/sources (all files). Each is an OS edge: the real ones (OSHI for battery /
 * CPU / memory, the reference's AppleScript / JXA scripts as resources for now playing and unread
 * mail, argv only, nothing user-supplied spliced into a script) live in main; fakes in testFixtures
 * (`fakes/LiveFakes.kt`). A reader that is missing from [LiveSources] makes its keys say
 * "Not available"; the clock needs no reader (time comes from the service's `Clock`).
 */

/** `live.source` of a key (live/config.ts `LIVE_SOURCES`). */
enum class LiveSourceId(val wire: String) {
    Cpu("cpu"),
    Memory("memory"),
    Battery("battery"),
    Clock("clock"),
    NowPlaying("nowPlaying"),
    UnreadMail("unreadMail"),
    ;

    companion object {
        fun fromWire(value: String): LiveSourceId? = entries.firstOrNull { it.wire == value }
    }
}

/** Cumulative CPU times (all cores); the sampler turns two of them into a load. */
data class CpuTimes(val idle: Double, val total: Double)

/** Synchronous like `os.cpus()` in the reference: cheap, never spawns a process. */
fun interface CpuTimesReader {
    fun read(): CpuTimes
}

data class MemoryReading(val total: Long, val used: Long)

fun interface MemoryReader {
    /** null = cannot be read on this computer. */
    suspend fun read(): MemoryReading?
}

data class BatteryReading(
    /** 0..1 */
    val level: Double,
    /** On mains power (charging, charged or "not charging" while plugged in). */
    val pluggedIn: Boolean,
    val charging: Boolean,
)

fun interface BatteryReader {
    /** null = this computer has no battery (or it can't be read): the key says "No battery". */
    suspend fun read(): BatteryReading?
}

data class NowPlaying(
    /** "Spotify" or "Music". */
    val app: String,
    val playing: Boolean,
    val title: String,
    val artist: String,
    val artworkUrl: String? = null,
)

interface NowPlayingReader {
    /** null = nothing is playing or paused (or no player is running). */
    suspend fun read(): NowPlaying?

    /** PNG of at most 256 px of the track's artwork, or null. */
    suspend fun artwork(track: NowPlaying): ByteArray?
}

fun interface UnreadMailReader {
    /** Unread count of [app] (null = the default mail app); null = cannot be read. */
    suspend fun read(app: String?): Int?
}

/** Meeting app state (live/meeting.ts `MeetingState`); a null field = unknown. */
data class MeetingState(val muted: Boolean? = null, val cameraOn: Boolean? = null, val handRaised: Boolean? = null)

fun interface MeetingStateReader {
    suspend fun read(): MeetingState?
}

/** The readers this computer has (live/service.ts `LiveSources`); null = "Not available". */
data class LiveSources(
    val cpuTimes: CpuTimesReader? = null,
    val memory: MemoryReader? = null,
    val battery: BatteryReader? = null,
    val nowPlaying: NowPlayingReader? = null,
    val unreadMail: UnreadMailReader? = null,
    val meeting: MeetingStateReader? = null,
    /** Builtin toggles this computer supports (live/toggles.ts, meeting.ts); a missing one answers "Not available". */
    val toggles: Map<ToggleBuiltinId, ToggleBackend> = emptyMap(),
) {
    companion object {
        val NONE = LiveSources()
    }
}
