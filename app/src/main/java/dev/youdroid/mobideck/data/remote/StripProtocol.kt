package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.StripApp
import dev.youdroid.mobideck.domain.remote.StripItem
import dev.youdroid.mobideck.domain.remote.TouchStrip
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray

// PROTOCOL.md v1.2. Items are decoded by hand from JsonObjects so an unknown `kind` from a newer
// companion is skipped instead of failing the whole strip.

@Serializable
internal data class StripAppDto(val name: String = "", val image: String? = null)

private const val MAX_ITEMS = 12
private const val MAX_CONTROLS = 6
private const val MAX_SCRUBBER_ENTRIES = 64
private const val MAX_STRIP_LABEL = 24
private const val MAX_STRIP_GLYPH = 4
private const val DEFAULT_STEP = 1f / 16
private val ICON_NAME = Regex("^[a-z0-9-]{1,32}$")
private val ALLOWED_ID_PREFIXES = listOf("strip:", "fn:")

internal fun ServerMessage.Strip.toDomain() = TouchStrip(
    app = app?.let { StripApp(it.name.take(MAX_STRIP_LABEL), it.image.validImageHash()) },
    escape = escape?.toItem() as? StripItem.Button,
    items = items.mapNotNull { it.toItem() }.take(MAX_ITEMS),
    controls = controls.mapNotNull { it.toItem() }.take(MAX_CONTROLS),
    functionKeys = functionKeys,
)

private fun JsonElement.toItem(): StripItem? {
    val obj = this as? JsonObject ?: return null
    fun string(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    val id = string("id")?.takeIf { id -> ALLOWED_ID_PREFIXES.any(id::startsWith) } ?: return null
    val label = string("label").orEmpty().take(MAX_STRIP_LABEL)
    val glyph = string("glyph")?.takeIf { it.isNotBlank() }?.let { takeGraphemes(it, MAX_STRIP_GLYPH) }
    val image = string("image").validImageHash()
    val icon = string("icon")?.takeIf(ICON_NAME::matches)
    return when (string("kind")) {
        "button" -> StripItem.Button(id, label, glyph, image, icon, string("background").toRgbOrNull())
        "slider" -> StripItem.Slider(
            id, label, glyph, image, icon,
            value = (obj["value"] as? JsonPrimitive)?.floatOrNull?.coerceIn(0f, 1f) ?: 0f,
            step = (obj["step"] as? JsonPrimitive)?.floatOrNull?.takeIf { it > 0f && it <= 1f } ?: DEFAULT_STEP,
        )
        "scrubber" -> StripItem.Scrubber(
            id, label, glyph, image, icon,
            entries = runCatching { obj["items"]?.jsonArray }.getOrNull().orEmpty()
                .mapNotNull { it.toItemAsButton() }
                .take(MAX_SCRUBBER_ENTRIES),
        )
        else -> null // a kind from a newer companion
    }
}

/** Scrubber entries have no `kind`; they are pressable like buttons. */
private fun JsonElement.toItemAsButton(): StripItem.Button? {
    val obj = this as? JsonObject ?: return null
    val withKind = JsonObject(obj + ("kind" to JsonPrimitive("button")))
    return withKind.toItem() as? StripItem.Button
}

internal fun ServerMessage.SliderValue.clampedValue(): Float = value.coerceIn(0f, 1f)
