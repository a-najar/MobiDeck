package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.actions.Platform
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// v1.3 named icons: the normative name list (PROTOCOL.md "v1.3") and the automatic icon a key gets
// from its action. Pure. Reference: desktop-companion/src/icons.ts.

val ICON_NAMES: List<String> = listOf(
    // media
    "play-pause", "play", "pause", "stop", "previous", "next", "rewind", "fast-forward", "shuffle", "repeat",
    // audio
    "volume", "volume-down", "volume-up", "mute", "mic", "mic-off",
    // display
    "brightness", "brightness-down", "brightness-up", "screenshot", "window", "grid", "mission-control",
    // system
    "escape", "lock", "sleep", "power", "settings", "search", "keyboard", "emoji", "fn",
    // web / files
    "globe", "back", "forward", "reload", "new-tab", "close", "home", "link", "folder", "file", "download",
    // edit
    "copy", "paste", "cut", "undo", "redo", "bold", "italic", "underline", "checklist", "comment", "duplicate",
    // dev
    "terminal", "code", "run", "debug", "split", "clear",
    // comms
    "message", "mail", "camera", "record", "phone",
    // generic
    "star", "heart", "bolt", "bell", "text", "command",
    // v1.4 live
    "cpu", "memory", "battery", "battery-charging", "clock", "calendar", "timer", "music",
    // v1.4 meeting
    "camera-off", "hand", "phone-off", "bell-off", "coffee",
    // v1.4 input
    "clipboard", "snippet", "trackpad", "mouse",
    // v1.4 deck
    "folder-open", "profile", "qr-code", "layers", "share", "import", "export",
)

private val ICON_SET = ICON_NAMES.toSet()

fun isIconName(value: String): Boolean = value in ICON_SET

private val MEETING_ICONS = mapOf("toggleMute" to "mic-off", "toggleVideo" to "camera-off", "raiseHand" to "hand", "leave" to "phone-off")

private val MEDIA_ICONS = mapOf(
    "playPause" to "play-pause", "next" to "next", "previous" to "previous",
    "volumeUp" to "volume-up", "volumeDown" to "volume-down", "mute" to "mute",
)

/** "<primary> + key" where primary is cmd (mac) or ctrl. */
private val EDIT_SHORTCUTS = mapOf(
    "c" to "copy", "v" to "paste", "x" to "cut", "z" to "undo", "y" to "redo", "f" to "search",
    "t" to "new-tab", "w" to "close", "r" to "reload", "b" to "bold", "i" to "italic", "u" to "underline",
)

internal val TOGGLE_ICONS = mapOf(
    "mute" to "mute", "micMute" to "mic", "keepAwake" to "coffee", "doNotDisturb" to "bell-off",
    "meetingMute" to "mic", "meetingCamera" to "camera", "meetingHand" to "hand",
)

internal val LIVE_ICONS = mapOf(
    "cpu" to "cpu", "memory" to "memory", "battery" to "battery", "clock" to "clock", "nowPlaying" to "music", "unreadMail" to "mail",
)

private fun hotkeyIcon(keys: List<String>): String {
    val split = splitHotkey(keys).getOrNull() ?: return "keyboard"
    val mods = split.modifiers.map { if (it == "win") "cmd" else it }.toSet()
    val key = split.key
    return when {
        mods.isEmpty() && key == "escape" -> "escape"
        mods == setOf("cmd", "shift") && key in setOf("3", "4", "5", "s") -> "screenshot"
        mods == setOf("ctrl", "alt") && key == "s" -> "screenshot"
        mods.size == 2 && ("cmd" in mods || "ctrl" in mods) && "shift" in mods && key == "z" -> "redo"
        mods.size == 1 && ("cmd" in mods || "ctrl" in mods) -> EDIT_SHORTCUTS[key] ?: "keyboard"
        else -> "keyboard"
    }
}

/**
 * The icon a key gets when its author set neither `image` nor `icon`; null for `openApp` (it gets the
 * app's real icon as its image) and for actions not available on [platform].
 */
fun deriveIcon(action: JsonObject?, platform: Platform = Platform.Unsupported): String? {
    if (action == null) return null
    return when (action.str("type")) {
        null -> {
            val chosen = when (platform) {
                Platform.Mac -> action.obj("mac")
                Platform.Windows -> action.obj("windows")
                Platform.Unsupported -> action.obj("mac") ?: action.obj("windows")
            }
            chosen?.let { deriveIcon(it, platform) }
        }
        "media" -> MEDIA_ICONS[action.str("command")]
        "openUrl" -> "globe"
        "text" -> "text"
        "shell" -> "terminal"
        "hotkey" -> hotkeyIcon((action["keys"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content })
        "openApp" -> null
        "multi" -> {
            val steps = (action["actions"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it.str("type") != "delay" }
            val icons = steps.map { deriveIcon(it, platform) }.toSet()
            if (icons.size == 1) icons.first() ?: "command" else "command"
        }
        "delay" -> "timer"
        "meeting" -> MEETING_ICONS[action.str("command")]
        "snippet" -> "snippet"
        "pasteClip", "sendClipboard" -> "clipboard"
        "sendFiles" -> "share"
        else -> null
    }
}

/**
 * The icon a key shows: the author's, else none when it has a picture, else derived from what it is
 * (folder/back/toggle/live) or from its action. Reference: `keyIcon` in config.ts.
 */
fun keyIcon(key: ConfigKey, platform: Platform = Platform.Unsupported): String? {
    key.icon?.let { return it }
    if (key.image != null) return null
    if (key.folder != null) return "folder"
    if (key.back) return "back"
    key.toggle?.let { toggle ->
        val builtin = toggle.str("builtin")
        return if (builtin != null) TOGGLE_ICONS[builtin] else deriveIcon(toggle.obj("on"), platform) ?: "command"
    }
    key.live?.let { return LIVE_ICONS[it.str("source")] }
    return deriveIcon(key.action, platform)
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
