package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.isIconName
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.desktop.server.storage.booleanValue
import dev.youdroid.mobideck.desktop.server.storage.integerValue
import dev.youdroid.mobideck.desktop.server.storage.stringValue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// v1.4 live keys and toggle keys: the `live` / `toggle` fields of a key in profile.json — types and
// PURE validation. Port of desktop-companion/src/live/config.ts. Behaviour lives in LiveKeyService.
// ConfigKey keeps both blocks as the JSON written in the file (so unknown keys survive a rewrite);
// the service reads them through [liveConfigOf] / [toggleConfigOf].

object LiveLimits {
    const val MIN_INTERVAL_MS = 1_000L
    const val MAX_INTERVAL_MS = 300_000L
    const val MAX_APP_NAME = 256
    const val MAX_TOGGLE_LABEL = 24
}

enum class ClockFormat(val wire: String) {
    H24("24h"),
    H12("12h"),
    ;

    companion object {
        fun fromWire(value: String): ClockFormat? = entries.firstOrNull { it.wire == value }
    }
}

/** A key's `live` block (live/config.ts `LiveKeyConfig`). */
data class LiveKeyConfig(
    val source: LiveSourceId,
    /** Refresh period; each source has its own default ([LiveKeyService.DEFAULT_INTERVAL_MS]). */
    val intervalMs: Long? = null,
    /** clock only; default 24h. */
    val format: ClockFormat? = null,
    /** clock only; default false. */
    val seconds: Boolean? = null,
    /** nowPlaying only: send the artwork as the key's image; default true. */
    val artwork: Boolean? = null,
    /** unreadMail only: the mail app to ask; default the platform's usual one. */
    val app: String? = null,
)

/** Toggles whose state the desktop can read (or track) itself (live/config.ts `TOGGLE_BUILTINS`). */
enum class ToggleBuiltinId(val wire: String) {
    Mute("mute"),
    MicMute("micMute"),
    KeepAwake("keepAwake"),
    DoNotDisturb("doNotDisturb"),
    MeetingMute("meetingMute"),
    MeetingCamera("meetingCamera"),
    MeetingHand("meetingHand"),
    ;

    companion object {
        fun fromWire(value: String): ToggleBuiltinId? = entries.firstOrNull { it.wire == value }
    }
}

/** A key's `toggle` block; [onLabel] / [onIcon] are shown while it is on (absent = the key's own). */
sealed interface ToggleConfig {
    val onLabel: String?
    val onIcon: String?

    data class Builtin(val builtin: ToggleBuiltinId, override val onLabel: String? = null, override val onIcon: String? = null) : ToggleConfig

    /** Runs [on] when off and [off] when on; the state is tracked by the desktop (starts off). */
    data class Custom(val on: JsonObject, val off: JsonObject, override val onLabel: String? = null, override val onIcon: String? = null) : ToggleConfig
}

private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")

/** Port of `validateLiveConfig`: pushes errors under [path]; the config only when the block is valid. */
fun validateLiveConfig(value: JsonElement, path: String, errors: MutableList<ValidationError>): LiveKeyConfig? {
    val before = errors.size
    fun err(field: String, message: String) {
        errors += ValidationError(if (field.isEmpty()) path else "$path.$field", message)
    }
    if (value !is JsonObject) {
        err("", "must be an object like { \"source\": \"cpu\" }")
        return null
    }
    val source = value["source"]?.stringValue()?.let(LiveSourceId::fromWire)
    if (source == null) {
        err("source", "must be one of ${LiveSourceId.entries.joinToString(", ") { it.wire }}")
        return null
    }
    var live = LiveKeyConfig(source)

    value["intervalMs"]?.let { raw ->
        val interval = raw.integerValue()
        if (interval == null || interval < LiveLimits.MIN_INTERVAL_MS || interval > LiveLimits.MAX_INTERVAL_MS) {
            err("intervalMs", "must be an integer ${LiveLimits.MIN_INTERVAL_MS}..${LiveLimits.MAX_INTERVAL_MS}")
        } else {
            live = live.copy(intervalMs = interval)
        }
    }

    fun onlyFor(field: String, vararg sources: LiveSourceId): JsonElement? {
        val raw = value[field] ?: return null
        if (source !in sources) {
            err(field, "only applies to source ${sources.joinToString(" / ") { it.wire }}")
            return null
        }
        return raw
    }
    onlyFor("format", LiveSourceId.Clock)?.let { raw ->
        val format = raw.stringValue()?.let(ClockFormat::fromWire)
        if (format == null) err("format", "must be one of ${ClockFormat.entries.joinToString(", ") { it.wire }}") else live = live.copy(format = format)
    }
    onlyFor("seconds", LiveSourceId.Clock)?.let { raw ->
        val seconds = raw.booleanValue()
        if (seconds == null) err("seconds", "must be true or false") else live = live.copy(seconds = seconds)
    }
    onlyFor("artwork", LiveSourceId.NowPlaying)?.let { raw ->
        val artwork = raw.booleanValue()
        if (artwork == null) err("artwork", "must be true or false") else live = live.copy(artwork = artwork)
    }
    onlyFor("app", LiveSourceId.UnreadMail)?.let { raw ->
        val app = raw.stringValue()
        if (app == null || app.isBlank() || app.length > LiveLimits.MAX_APP_NAME || CONTROL_CHARS.containsMatchIn(app)) {
            err("app", "must be a non-empty string of at most ${LiveLimits.MAX_APP_NAME} chars")
        } else {
            live = live.copy(app = app)
        }
    }
    return live.takeIf { errors.size == before }
}

/**
 * Port of `validateToggleConfig`. Custom `on` / `off` actions are checked with [actions] (the
 * profile loader's validator), so they obey the same rules as any key action.
 */
fun validateToggleConfig(value: JsonElement, path: String, errors: MutableList<ValidationError>, actions: ActionValidator): ToggleConfig? {
    val before = errors.size
    if (value !is JsonObject) {
        errors += ValidationError(path, "must be an object: { \"builtin\": \"mute\" } or { \"on\": action, \"off\": action }")
        return null
    }
    var onLabel: String? = null
    value["onLabel"]?.let { raw ->
        val label = raw.stringValue()
        if (label == null || label.length > LiveLimits.MAX_TOGGLE_LABEL) {
            errors += ValidationError("$path.onLabel", "must be a string of at most ${LiveLimits.MAX_TOGGLE_LABEL} chars")
        } else {
            onLabel = label
        }
    }
    var onIcon: String? = null
    value["onIcon"]?.let { raw ->
        val icon = raw.stringValue()
        if (icon == null || !isIconName(icon)) errors += ValidationError("$path.onIcon", "must be one of the icon names (PROTOCOL.md v1.3 table)") else onIcon = icon
    }

    val builtinRaw = value["builtin"]
    val hasCustom = value["on"] != null || value["off"] != null
    if (builtinRaw != null) {
        if (hasCustom) errors += ValidationError(path, "use either \"builtin\" or \"on\"/\"off\", not both")
        val builtin = builtinRaw.stringValue()?.let(ToggleBuiltinId::fromWire)
        if (builtin == null) errors += ValidationError("$path.builtin", "must be one of ${ToggleBuiltinId.entries.joinToString(", ") { it.wire }}")
        return if (errors.size == before && builtin != null) ToggleConfig.Builtin(builtin, onLabel, onIcon) else null
    }
    val onRaw = value["on"]
    val offRaw = value["off"]
    if (onRaw == null || offRaw == null) {
        errors += ValidationError(path, "needs \"builtin\", or both \"on\" and \"off\" actions")
        return null
    }
    val on = actions.validate(onRaw, "$path.on", errors)
    val off = actions.validate(offRaw, "$path.off", errors)
    return if (errors.size == before && on != null && off != null) ToggleConfig.Custom(on, off, onLabel, onIcon) else null
}

/** The typed `live` block of an already-validated key (null when absent or, defensively, invalid). */
fun liveConfigOf(raw: JsonObject?): LiveKeyConfig? = raw?.let { validateLiveConfig(it, "live", mutableListOf()) }

/** The typed `toggle` block of an already-validated key. Its actions were validated by the loader. */
fun toggleConfigOf(raw: JsonObject?): ToggleConfig? =
    raw?.let { validateToggleConfig(it, "toggle", mutableListOf(), ActionValidator { action, _, _ -> action as? JsonObject }) }
