package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.Platform
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Small builders and readers for the profile.json action objects the catalogue assembles. Every
// action here is built from constants and checked parameters (never from raw window input).

internal fun action(type: String, vararg fields: Pair<String, Any>): JsonObject =
    JsonObject(linkedMapOf<String, JsonElement>("type" to JsonPrimitive(type)) + fields.map { (k, v) -> k to v.toJsonValue() })

internal fun hotkey(vararg keys: String): JsonObject = hotkey(keys.toList())

internal fun hotkey(keys: List<String>): JsonObject = action("hotkey", "keys" to JsonArray(keys.map(::JsonPrimitive)))

/** A platform variant `{ "mac": …, "windows": … }`; a null side is left out. */
internal fun variant(mac: JsonObject? = null, windows: JsonObject? = null): JsonObject =
    JsonObject(buildMap {
        mac?.let { put("mac", it) }
        windows?.let { put("windows", it) }
    })

/** `{ "<this platform>": action }`: recorded or typed on this computer, for this computer. */
internal fun onlyOn(platform: Platform, action: JsonObject): JsonObject = when (platform) {
    Platform.Mac -> variant(mac = action)
    Platform.Windows -> variant(windows = action)
    Platform.Unsupported -> action
}

internal val Platform.sideName: String?
    get() = when (this) {
        Platform.Mac -> "mac"
        Platform.Windows -> "windows"
        Platform.Unsupported -> null
    }

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()

internal fun JsonObject.objectAt(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

private fun Any.toJsonValue(): JsonElement = when (this) {
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    else -> error("unsupported JSON value ${this::class.simpleName}")
}
