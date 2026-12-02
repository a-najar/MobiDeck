package dev.youdroid.mobideck.desktop.server.actions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A key action as written in profile.json, after validation ([ActionValidator]).
 * Reference: desktop-companion/src/actions/types.ts. Actions never leave this computer.
 */
sealed interface Action {
    data class Hotkey(val keys: List<String>) : Action

    data class OpenUrl(val url: String) : Action

    data class OpenApp(val app: String) : Action

    data class Media(val command: MediaCommand, val app: String? = null) : Action

    data class Text(val text: String) : Action

    data class Shell(val command: String) : Action

    data class Multi(val actions: List<Action>, val delayMs: Int) : Action

    /** v1.4: a pause, valid only as a step of a [Multi]. */
    data class Delay(val ms: Int) : Action

    /** v1.4 meeting controls; `app == null` means whichever supported meeting app is running. */
    data class Meeting(val command: MeetingCommand, val app: MeetingApp? = null) : Action

    /** v1.4: types profile snippet [snippet] (by id), placeholders expanded at press time. */
    data class Snippet(val snippet: String) : Action

    /** v1.4: types the [index]-th most recent clipboard history item (0 = newest). */
    data class PasteClip(val index: Int) : Action

    /** v1.6 relay: `to` is "other" or a serverId; [toName] is for display only. */
    data class SendClipboard(val to: String, val toName: String? = null) : Action

    data class SendFiles(val to: String, val toName: String? = null) : Action

    /** Per-platform variant: a missing side means "not available on this computer". */
    data class PlatformVariant(val mac: Action? = null, val windows: Action? = null) : Action {
        fun side(platform: Platform): Action? = when (platform) {
            Platform.Mac -> mac
            Platform.Windows -> windows
            Platform.Unsupported -> null
        }
    }
}

enum class MediaCommand(val wire: String) {
    PlayPause("playPause"),
    Next("next"),
    Previous("previous"),
    VolumeUp("volumeUp"),
    VolumeDown("volumeDown"),
    Mute("mute"),
    ;

    companion object {
        fun fromWire(value: String): MediaCommand? = entries.firstOrNull { it.wire == value }
    }
}

enum class MeetingCommand(val wire: String) {
    ToggleMute("toggleMute"),
    ToggleVideo("toggleVideo"),
    RaiseHand("raiseHand"),
    Leave("leave"),
    ;

    companion object {
        fun fromWire(value: String): MeetingCommand? = entries.firstOrNull { it.wire == value }
    }
}

enum class MeetingApp(val wire: String) {
    Zoom("zoom"),
    Teams("teams"),
    Meet("meet"),
    ;

    companion object {
        fun fromWire(value: String): MeetingApp? = entries.firstOrNull { it.wire == value }
    }
}

/** The profile.json form of [action] (what [ActionValidator] reads back unchanged). */
fun Action.toJson(): JsonObject = buildJsonObject {
    when (val action = this@toJson) {
        is Action.Hotkey -> {
            put("type", "hotkey")
            put("keys", JsonArray(action.keys.map(::JsonPrimitive)))
        }
        is Action.OpenUrl -> typed("openUrl") { put("url", action.url) }
        is Action.OpenApp -> typed("openApp") { put("app", action.app) }
        is Action.Media -> typed("media") {
            put("command", action.command.wire)
            action.app?.let { put("app", it) }
        }
        is Action.Text -> typed("text") { put("text", action.text) }
        is Action.Shell -> typed("shell") { put("command", action.command) }
        is Action.Multi -> typed("multi") {
            put("actions", JsonArray(action.actions.map { it.toJson() }))
            put("delayMs", action.delayMs)
        }
        is Action.Delay -> typed("delay") { put("ms", action.ms) }
        is Action.Meeting -> typed("meeting") {
            put("command", action.command.wire)
            action.app?.let { put("app", it.wire) }
        }
        is Action.Snippet -> typed("snippet") { put("snippet", action.snippet) }
        is Action.PasteClip -> typed("pasteClip") { put("index", action.index) }
        is Action.SendClipboard -> typed("sendClipboard") {
            put("to", action.to)
            action.toName?.let { put("toName", it) }
        }
        is Action.SendFiles -> typed("sendFiles") {
            put("to", action.to)
            action.toName?.let { put("toName", it) }
        }
        is Action.PlatformVariant -> {
            action.mac?.let { put("mac", it.toJson()) }
            action.windows?.let { put("windows", it.toJson()) }
        }
    }
}

private inline fun JsonObjectBuilder.typed(type: String, fields: JsonObjectBuilder.() -> Unit) {
    put("type", type)
    fields()
}
