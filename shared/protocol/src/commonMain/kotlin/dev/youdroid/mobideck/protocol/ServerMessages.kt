package dev.youdroid.mobideck.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Typed builders for the server role: the [ServerMessage] fields that are raw JSON on the phone. */
object ServerMessages {
    const val DEFAULT_CAMERA_WIDTH = 1280
    const val DEFAULT_CAMERA_HEIGHT = 720
    const val DEFAULT_CAMERA_FPS = 30

    fun welcome(serverId: String, serverName: String, token: String?, features: Collection<String>) =
        ServerMessage.Welcome(RemoteProtocol.VERSION, serverId, serverName, token, features.map(::JsonPrimitive))

    fun features(features: Collection<String>) = ServerMessage.Features(features.map(::JsonPrimitive))

    fun keyState(keys: List<WireKeyState>, replace: Boolean = false) = ServerMessage.KeyState(replace, keys.map(WireKeyState::toJson))

    /** `strip` with `app` / `escape` as explicit `null` when absent, like the reference server. */
    fun strip(
        app: StripAppDto?,
        escape: JsonElement?,
        items: List<JsonElement>,
        controls: List<JsonElement>,
        functionKeys: Boolean,
    ) = ServerMessage.Strip(
        app = app?.let { buildJsonObject { put("name", it.name); it.image?.let { image -> put("image", image) } } } ?: JsonNull,
        escape = escape ?: JsonNull,
        items = items,
        controls = controls,
        functionKeys = functionKeys,
    )

    fun profiles(active: String, profiles: List<WireProfileSummary>) = ServerMessage.Profiles(active, profiles.map(WireProfileSummary::toJson))
}

/**
 * v1.4: one key's override; null fields mean "the layout's value", only [id] = clear. The server
 * normalises values (truncation, clamping) before building one — see the reference
 * `normaliseKeyState` in desktop-companion/src/protocol.ts.
 */
data class WireKeyState(
    val id: String,
    val on: Boolean? = null,
    val label: String? = null,
    val caption: String? = null,
    val icon: String? = null,
    val image: String? = null,
    val value: Double? = null,
    val badge: Int? = null,
) {
    fun toJson(): JsonElement = buildJsonObject {
        put("id", id)
        on?.let { put("on", it) }
        label?.let { put("label", it) }
        caption?.let { put("caption", it) }
        icon?.let { put("icon", it) }
        image?.let { put("image", it) }
        value?.let { put("value", it) }
        badge?.let { put("badge", it) }
    }
}

/** v1.4: an entry of `profiles.profiles`. */
data class WireProfileSummary(val id: String, val name: String) {
    fun toJson(): JsonElement = JsonObject(mapOf("id" to JsonPrimitive(id), "name" to JsonPrimitive(name)))
}
