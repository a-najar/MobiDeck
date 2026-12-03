package dev.youdroid.mobideck.desktop.server.strip

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Built-in strip entries: Esc, F1–F12, the control-strip controls and the emoji scrubber.
// Reference: desktop-companion/src/strip/builtins.ts. Built-ins send a named icon (v1.3) and never
// an emoji glyph or a colour — except the emoji scrubber's own entries, which are emoji by nature.

object StripIds {
    const val STRIP_PREFIX = "strip:"
    const val FN_PREFIX = "fn:"
    const val ESCAPE_ID = "${STRIP_PREFIX}esc"
    const val FUNCTION_KEY_COUNT = 12

    /** True for an id the strip (not the profile) answers: `strip:*` and `fn:*`. */
    fun isStripId(id: String): Boolean = id.startsWith(STRIP_PREFIX) || id.startsWith(FN_PREFIX)
}

internal fun hotkeyAction(vararg keys: String): JsonObject = buildJsonObject {
    put("type", "hotkey")
    put("keys", JsonArray(keys.map(::JsonPrimitive)))
}

internal fun mediaAction(command: String, app: String? = null): JsonObject = buildJsonObject {
    put("type", "media")
    put("command", command)
    app?.let { put("app", it) }
}

private fun textAction(text: String): JsonObject = buildJsonObject {
    put("type", "text")
    put("text", text)
}

val ESCAPE_ACTION: JsonObject = hotkeyAction("escape")

private val FUNCTION_KEY = Regex("^fn:f([1-9]|1[0-2])$")

/** `fn:f1` … `fn:f12` → hotkey f1 … f12; anything else → null. */
fun functionKeyAction(id: String): JsonObject? = FUNCTION_KEY.find(id)?.let { hotkeyAction("f${it.groupValues[1]}") }

data class SliderFace(val label: String, val icon: String)

val SLIDER_FACES: Map<SliderId, SliderFace> = mapOf(
    SliderId.Brightness to SliderFace("Brightness", "brightness"),
    SliderId.Volume to SliderFace("Volume", "volume"),
)

private class MediaButton(val label: String, val icon: String, val command: String)

private val MEDIA_BUTTONS = mapOf(
    "mute" to MediaButton("Mute", "mute", "mute"),
    "playPause" to MediaButton("Play/Pause", "play-pause", "playPause"),
    "previous" to MediaButton("Previous", "previous", "previous"),
    "next" to MediaButton("Next", "next", "next"),
)

/** ~24 common emoji; each entry types its emoji through the ordinary `text` action. */
val EMOJI: List<String> = listOf(
    "😀", "😂", "😊", "😍", "😘", "😎", "🤔", "😅", "😢", "😭", "😡", "😮",
    "👍", "👎", "👏", "🙏", "🙌", "💪", "👋", "🎉", "❤️", "🔥", "✅", "💯",
)

fun emojiScrubber(): StripScrubberConfig = StripScrubberConfig(
    id = "emoji",
    label = "Emoji",
    icon = "emoji",
    items = EMOJI.map { glyph -> StripScrubberEntryConfig(label = "", glyph = glyph, action = textAction(glyph)) },
)

/** A built-in placed in an app region or the control strip (`emoji` or a non-slider control). */
fun builtinItem(id: String): StripItemConfig {
    if (id == "emoji") return emojiScrubber()
    val face = MEDIA_BUTTONS[id] ?: error("not a built-in strip item: $id")
    return StripButtonConfig(id = id, label = face.label, icon = face.icon, action = mediaAction(face.command))
}
