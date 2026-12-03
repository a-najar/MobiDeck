package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.images.sha256Hex
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateUpdate
import dev.youdroid.mobideck.protocol.WireKeyState
import java.net.URI
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

// What each live source shows on its key: PURE functions from a reading to an override, and the
// parsers of the reference scripts' output. Ports of desktop-companion/src/live/sources/*.ts,
// live/toggles.ts and live/meeting.ts (the parts without OS access).

const val NOT_AVAILABLE_CAPTION = "Not available"

fun clamp01(value: Double): Double = value.coerceIn(0.0, 1.0)

/** `Math.round(fraction * 100)%`. */
fun percent(fraction: Double): String = "${Math.round(clamp01(fraction) * 100)}%"

private fun override(id: String, caption: String? = null, label: String? = null, value: Double? = null, icon: String? = null, badge: Int? = null) =
    KeyStateUpdate(WireKeyState(id, label = label, caption = caption, value = value, icon = icon, badge = badge))

fun notAvailable(id: String) = override(id, caption = NOT_AVAILABLE_CAPTION)

// ---- clock (sources/clock.ts) -----------------------------------------------------------------

data class ClockText(val time: String, val date: String)

private val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

private fun two(n: Int) = n.toString().padStart(2, '0')

/**
 * English day and month names on purpose: the phone may use another locale than the computer, and a
 * fixed form keeps the 24-character caption predictable.
 */
fun formatClock(at: LocalDateTime, format: ClockFormat = ClockFormat.H24, seconds: Boolean = false): ClockText {
    val h = at.hour
    val tail = two(at.minute) + if (seconds) ":${two(at.second)}" else ""
    val time = if (format == ClockFormat.H12) "${if (h % 12 == 0) 12 else h % 12}:$tail ${if (h < 12) "AM" else "PM"}" else "${two(h)}:$tail"
    return ClockText(time, "${DAYS[at.dayOfWeek.value - 1]} ${at.dayOfMonth} ${MONTHS[at.monthValue - 1]}")
}

fun clockOverride(id: String, at: LocalDateTime, format: ClockFormat? = null, seconds: Boolean? = null): KeyStateUpdate {
    val text = formatClock(at, format ?: ClockFormat.H24, seconds == true)
    return override(id, label = text.time, caption = text.date)
}

/** Ms until the shown text can next change (the next second or minute), so the key flips on time. */
fun msUntilNextTick(at: LocalDateTime, seconds: Boolean): Long {
    val ms = at.nano / 1_000_000L
    return if (seconds) 1_000L - ms else (60L - at.second) * 1_000L - ms
}

// ---- cpu (sources/cpu.ts) ---------------------------------------------------------------------

/**
 * Each [sample] gives the busy fraction since the previous one (the first: since boot, a fair first
 * guess that keeps the key from starting blank); null when no time elapsed.
 */
class CpuSampler(private val read: CpuTimesReader) {
    private var previous: CpuTimes? = null

    fun sample(): Double? {
        val current = read.read()
        val base = previous ?: CpuTimes(0.0, 0.0)
        previous = current
        val total = current.total - base.total
        if (!(total > 0)) return null
        return clamp01(1 - (current.idle - base.idle) / total)
    }
}

fun cpuOverride(id: String, busy: Double?): KeyStateUpdate =
    if (busy == null) override(id, caption = "…") else override(id, caption = percent(busy), value = clamp01(busy))

// ---- memory (sources/memory.ts) ---------------------------------------------------------------

private const val GIB = 1024.0 * 1024 * 1024

fun memoryOverride(id: String, reading: MemoryReading?): KeyStateUpdate {
    if (reading == null || reading.total <= 0) return notAvailable(id)
    val fraction = clamp01(reading.used.toDouble() / reading.total)
    return override(id, caption = "${percent(fraction)} · ${String.format(Locale.ROOT, "%.1f", reading.used / GIB)} GB", value = fraction)
}

// ---- battery (sources/battery.ts) -------------------------------------------------------------

/** A computer without a battery says "No battery" rather than a fake 100 %. */
fun batteryOverride(id: String, reading: BatteryReading?): KeyStateUpdate {
    if (reading == null) return override(id, caption = "No battery")
    return override(
        id,
        caption = if (reading.charging) "${percent(reading.level)} · charging" else percent(reading.level),
        value = reading.level,
        icon = if (reading.pluggedIn) "battery-charging" else "battery",
    )
}

// ---- unread mail (sources/unread-mail.ts) -----------------------------------------------------

private val MAC_MAIL_APPS = mapOf("mail" to "Mail", "apple mail" to "Mail", "outlook" to "Microsoft Outlook", "microsoft outlook" to "Microsoft Outlook")

/** The macOS application to ask for a key's `live.app` (default Mail); null = not one we know. */
fun macMailApp(app: String?): String? = MAC_MAIL_APPS[(app ?: "Mail").trim().lowercase()]

/** On Windows only classic Outlook can be asked. */
fun isWindowsOutlook(app: String?): Boolean = app == null || Regex("^(microsoft )?outlook$", RegexOption.IGNORE_CASE).matches(app.trim())

/** A bare non-negative integer of at most 7 digits. */
fun parseCount(text: String): Int? = text.trim().takeIf { Regex("^\\d{1,7}$").matches(it) }?.toInt()

fun unreadMailOverride(id: String, count: Int?, available: Boolean): KeyStateUpdate = when {
    !available -> notAvailable(id)
    count == null -> override(id, caption = "Not running")
    else -> override(id, caption = if (count == 0) "No unread" else "$count unread", badge = count)
}

// ---- now playing (sources/now-playing.ts) -----------------------------------------------------

private const val MAX_TRACK_FIELD = 256

/** Parses the now-playing script's answer; anything unexpected → null. */
fun parseNowPlaying(text: String): NowPlaying? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val raw = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject ?: return null
    val app = (raw["app"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val playing = (raw["playing"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    if ((app != "Spotify" && app != "Music") || playing == null) return null
    fun field(name: String) = (raw[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(MAX_TRACK_FIELD) ?: ""
    val url = field("artworkUrl")
    return NowPlaying(app, playing, field("title"), field("artist"), url.takeIf { it.isNotEmpty() && isSpotifyArtworkUrl(it) })
}

/** Only https on Spotify's image CDN: the URL comes from another app, so it is not trusted blindly. */
fun isSpotifyArtworkUrl(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return uri.scheme == "https" && (host == "i.scdn.co" || host.endsWith(".scdn.co") || host.endsWith(".spotifycdn.com"))
}

/** Identity of a track's artwork, so it is fetched once per track. */
fun artworkKey(track: NowPlaying): String = listOf(track.app, track.title, track.artist, track.artworkUrl.orEmpty()).joinToString("\u0000")

/**
 * Turns readings into overrides, fetching the artwork once per track (now-playing.ts
 * `createNowPlayingSource`). [tick] is the source's tick; `artwork = false` on the key skips pictures.
 */
class NowPlayingSource(private val reader: NowPlayingReader?) {
    private var lastKey: String? = null
    private var lastArt: Pair<String, ByteArray>? = null

    suspend fun tick(id: String, withArtwork: Boolean): KeyStateUpdate {
        val source = reader ?: return notAvailable(id)
        val track = source.read() ?: return override(id, caption = "Not playing")
        val label = track.title.ifEmpty { track.app }
        val caption = if (track.playing) track.artist.ifEmpty { track.app } else "Paused" + if (track.artist.isNotEmpty()) " · ${track.artist}" else ""
        val state = WireKeyState(id, label = label, caption = caption, icon = if (track.playing) "music" else "pause")
        if (!withArtwork) return KeyStateUpdate(state)
        val key = artworkKey(track)
        if (key != lastKey) {
            lastKey = key
            lastArt = source.artwork(track)?.let { sha256Hex(it) to it }
        }
        val art = lastArt ?: return KeyStateUpdate(state)
        return KeyStateUpdate(state.copy(image = art.first), art.second)
    }
}

// ---- toggles (live/service.ts toggleOverride, live/toggles.ts, live/meeting.ts) ----------------

/** What a toggle key shows: lit with the on look / off / no state (null). */
fun toggleOverride(id: String, toggle: ToggleConfig, on: Boolean?): KeyStateUpdate = when (on) {
    null -> KeyStateUpdate.clear(id)
    false -> KeyStateUpdate(WireKeyState(id, on = false))
    true -> KeyStateUpdate(WireKeyState(id, on = true, label = toggle.onLabel, icon = toggle.onIcon))
}

data class VolumeSettings(val outputMuted: Boolean? = null, val inputVolume: Int? = null)

/** Parses AppleScript's `get volume settings` record. */
fun parseVolumeSettings(text: String): VolumeSettings? {
    val muted = Regex("output muted:(true|false)").find(text)?.groupValues?.get(1)
    val input = Regex("input volume:(\\d+)").find(text)?.groupValues?.get(1)
    if (muted == null && input == null) return null
    return VolumeSettings(muted?.let { it == "true" }, input?.toIntOrNull())
}

/** Focus is on when the assertion store holds a record. */
fun parseFocusAssertions(text: String): Boolean? {
    val json = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
    val data = json["data"] as? JsonArray ?: return null
    return data.any { entry -> ((entry as? JsonObject)?.get("storeAssertionRecords") as? JsonArray)?.isNotEmpty() == true }
}

/** Reads Zoom's "Meeting" menu item titles. No meeting / unknown titles → null. */
fun parseZoomMeetingMenu(text: String): MeetingState? {
    val names = runCatching { Json.parseToJsonElement(text.trim().ifEmpty { "null" }) }.getOrNull() as? JsonArray ?: return null
    val titles = names.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.lowercase() }.toSet()
    fun pick(onTitle: String, offTitle: String): Boolean? = when {
        onTitle in titles -> true
        offTitle in titles -> false
        else -> null
    }
    val state = MeetingState(
        muted = pick("unmute audio", "mute audio"),
        cameraOn = pick("stop video", "start video"),
        handRaised = pick("lower hand", "raise hand"),
    )
    return state.takeIf { it != MeetingState() }
}
