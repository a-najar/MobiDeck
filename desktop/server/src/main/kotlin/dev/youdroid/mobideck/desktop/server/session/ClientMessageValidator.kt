package dev.youdroid.mobideck.desktop.server.session

import dev.youdroid.mobideck.desktop.server.deck.Gestures
import dev.youdroid.mobideck.desktop.server.deck.KEY_NAMES
import dev.youdroid.mobideck.desktop.server.deck.MODIFIER_NAMES
import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.ErrorCodes
import dev.youdroid.mobideck.protocol.RemoteProtocol
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** Protocol limits the server enforces (PROTOCOL.md; reference: desktop-companion/src/protocol.ts). */
object ProtocolLimits {
    const val HANDSHAKE_TIMEOUT_MS = 10_000L
    const val MAX_PRESSES_PER_SECOND = 20

    /** v1.1: getImage above this is rate-limited (connection stays open). */
    const val MAX_IMAGE_REQUESTS_PER_SECOND = 64

    /** v1.2: `slide` has its own limit. */
    const val MAX_SLIDES_PER_SECOND = 30
    const val MAX_DEVICE_NAME_LENGTH = 64
    const val MAX_RESULT_MESSAGE_LENGTH = 200
    const val MAX_REQUEST_ID_LENGTH = 128
    const val MAX_FEATURES = 32

    /** pointer + scroll together. */
    const val MAX_MOTION_PER_SECOND = 120

    /** click + typeText + typeKey together. */
    const val MAX_INPUT_PER_SECOND = 30
    const val MAX_POINTER_DELTA = 1000.0
    const val MAX_TYPE_TEXT = 256
    const val MAX_TYPE_KEY_MODIFIERS = 4
}

/** v1.6 relay messages: parsed by the relay service (phase 4); here only their type is known. */
val RELAY_MESSAGE_TYPES: Set<String> = setOf("peers", "clipRequest", "xferOffer", "xferAccept", "xferProgress", "xferEnd", "xferDone", "xferCancel")

/** Client message types only valid after authentication (→ NOT_AUTHENTICATED before). */
val AUTHENTICATED_TYPES: Set<String> =
    setOf("press", "getImage", "slide", "selectProfile", "pointer", "scroll", "click", "typeText", "typeKey", "cameraStatus") + RELAY_MESSAGE_TYPES

/** v1.4: the server feature each client message type needs (absent = always allowed). */
val FEATURE_FOR_MESSAGE: Map<String, String> = mapOf(
    "selectProfile" to "profiles",
    "pointer" to "pointer",
    "scroll" to "pointer",
    "click" to "pointer",
    "typeText" to "keyboard",
    "typeKey" to "keyboard",
    "cameraStatus" to "camera",
) + RELAY_MESSAGE_TYPES.associateWith { "relay" }

sealed interface ParseResult {
    data class Ok(val message: ClientMessage) : ParseResult

    /** A v1.6 relay message, structurally a JSON object; its content is checked by the relay service. */
    data class Relay(val type: String, val json: JsonObject) : ParseResult

    /** [code] is BAD_MESSAGE or UNSUPPORTED_VERSION; [type] when it could be read. */
    data class Bad(val code: String, val reason: String, val type: String? = null) : ParseResult
}

private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
private val BASE64URL = Regex("^[A-Za-z0-9_-]{1,256}$")
private val FEATURE_NAME = Regex("^[a-zA-Z]{1,32}$")
private val IMAGE_HASH = Regex("^[0-9a-f]{64}$")
private val PROFILE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val TYPE_TEXT_FORBIDDEN = Regex("[\\u0000-\\u0008\\u000b-\\u001f\\u007f]")
private val POINTER_BUTTONS = listOf("left", "right", "middle")
private val CLICK_STATES = listOf("click", "down", "up")
private val CAMERA_FACINGS = listOf("front", "back")

/**
 * Validates one text frame. Pure port of `parseClientMessage` (desktop-companion/src/protocol.ts):
 * same checks in the same order, so the same frames get the same error codes. Unknown fields are
 * ignored. Works on the raw JSON (a frame [RemoteProtocol.decodeClient] would reject as a whole may
 * still deserve a specific error, e.g. UNSUPPORTED_VERSION before any other field is looked at).
 */
fun parseClientMessage(raw: String): ParseResult {
    val data = try {
        Json.parseToJsonElement(raw)
    } catch (_: SerializationException) {
        return bad("Malformed JSON")
    }
    if (data !is JsonObject) return bad("Message must be a JSON object")
    val type = data["type"].string() ?: return bad("Missing string field \"type\"")
    return when (type) {
        "hello", "pair" -> parseHandshake(type, data)
        "press" -> parsePress(data)
        "getImage" -> parseGetImage(data)
        "slide" -> parseSlide(data)
        "selectProfile" -> parseSelectProfile(data)
        "pointer", "scroll" -> parseMotion(type, data)
        "click" -> parseClick(data)
        "typeText" -> parseTypeText(data)
        "typeKey" -> parseTypeKey(data)
        "cameraStatus" -> parseCameraStatus(data)
        in RELAY_MESSAGE_TYPES -> ParseResult.Relay(type, data)
        else -> bad("Unknown message type \"${type.take(32)}\"", type)
    }
}

/** pressResult.message is capped at 200 chars (UTF-16 units) by the spec. */
fun clampResultMessage(message: String): String =
    if (message.length <= ProtocolLimits.MAX_RESULT_MESSAGE_LENGTH) message else message.take(ProtocolLimits.MAX_RESULT_MESSAGE_LENGTH - 1) + "…"

private fun bad(reason: String, type: String? = null) = ParseResult.Bad(ErrorCodes.BAD_MESSAGE, reason, type)

private fun parseHandshake(type: String, data: JsonObject): ParseResult {
    // The version is checked first, so a future client with different fields gets UNSUPPORTED_VERSION.
    val v = data["v"].number() ?: return bad("Missing numeric field \"v\"", type)
    if (v != RemoteProtocol.VERSION.toDouble()) {
        return ParseResult.Bad(ErrorCodes.UNSUPPORTED_VERSION, "Protocol version ${formatNumber(v)} is not supported (server speaks 1)", type)
    }
    val deviceId = data["deviceId"].string()?.takeIf(UUID::matches) ?: return bad("\"deviceId\" must be a UUID", type)
    val deviceName = data["deviceName"].string()?.takeIf { it.length <= ProtocolLimits.MAX_DEVICE_NAME_LENGTH }
        ?: return bad("\"deviceName\" must be a string of at most ${ProtocolLimits.MAX_DEVICE_NAME_LENGTH} chars", type)
    val features = parseFeatureList(data["features"]) ?: return bad("\"features\" must be an array of at most ${ProtocolLimits.MAX_FEATURES} names", type)

    if (type == "hello") {
        val token = data["token"].string()?.takeIf(BASE64URL::matches) ?: return bad("\"token\" must be a base64url string", type)
        return ParseResult.Ok(ClientMessage.Hello(RemoteProtocol.VERSION, deviceId, deviceName, token, features))
    }
    // Any string: a wrong-format code is still a wrong code and must count as a failed attempt.
    val code = data["code"].string()?.takeIf { it.length <= MAX_CODE_LENGTH } ?: return bad("\"code\" must be a string", type)
    return ParseResult.Ok(ClientMessage.Pair(RemoteProtocol.VERSION, deviceId, deviceName, code, features))
}

/** v1.4 feature list: absent → []; malformed entries dropped; only a non-array or an oversized list is an error. */
fun parseFeatureList(value: JsonElement?): List<String>? {
    if (value == null) return emptyList()
    if (value !is JsonArray || value.size > ProtocolLimits.MAX_FEATURES) return null
    return value.mapNotNull { it.string()?.takeIf(FEATURE_NAME::matches) }.distinct()
}

/**
 * An optional field read the way the reference reads it (`data[key] ?? default`): JSON `null` counts
 * as absent. Only for fields the reference defaults with `??` (gesture, click state, modifiers).
 */
private fun JsonObject.optional(key: String): JsonElement? = this[key]?.takeUnless { it is JsonNull }

private fun parsePress(data: JsonObject): ParseResult {
    val keyId = data["keyId"].string()?.takeIf { it.isNotEmpty() && it.length <= MAX_ID_LENGTH }
        ?: return bad("\"keyId\" must be a non-empty string", "press")
    val requestId = data["requestId"].string()?.takeIf { it.isNotEmpty() && it.length <= ProtocolLimits.MAX_REQUEST_ID_LENGTH }
        ?: return bad("\"requestId\" must be a string of 1..${ProtocolLimits.MAX_REQUEST_ID_LENGTH} chars", "press")
    val gestureRaw = data.optional("gesture")
    val gesture = if (gestureRaw == null) Gestures.TAP else gestureRaw.string()?.takeIf { it in Gestures.ALL }
    gesture ?: return bad("\"gesture\" must be one of ${Gestures.ALL.joinToString(", ")}", "press")
    return ParseResult.Ok(ClientMessage.Press(keyId, requestId, gesture))
}

private fun parseGetImage(data: JsonObject): ParseResult {
    val hash = data["hash"].string()?.takeIf(IMAGE_HASH::matches) ?: return bad("\"hash\" must be 64 lowercase hex chars", "getImage")
    return ParseResult.Ok(ClientMessage.GetImage(hash))
}

private fun parseSlide(data: JsonObject): ParseResult {
    val id = data["id"].string()?.takeIf { it.isNotEmpty() && it.length <= MAX_ID_LENGTH } ?: return bad("\"id\" must be a non-empty string", "slide")
    val value = data["value"].number()?.takeIf { it.isFinite() } ?: return bad("\"value\" must be a finite number", "slide")
    return ParseResult.Ok(ClientMessage.Slide(id, value.coerceIn(0.0, 1.0).toFloat()))
}

private fun parseSelectProfile(data: JsonObject): ParseResult {
    val id = data["id"].string()?.takeIf(PROFILE_ID::matches) ?: return bad("\"id\" must match [A-Za-z0-9_-]{1,64}", "selectProfile")
    return ParseResult.Ok(ClientMessage.SelectProfile(id))
}

private fun parseMotion(type: String, data: JsonObject): ParseResult {
    val dx = data["dx"].number()?.takeIf { it.isFinite() }
    val dy = data["dy"].number()?.takeIf { it.isFinite() }
    if (dx == null || dy == null) return bad("\"dx\" and \"dy\" must be finite numbers", type)
    val cx = dx.coerceIn(-ProtocolLimits.MAX_POINTER_DELTA, ProtocolLimits.MAX_POINTER_DELTA).toFloat()
    val cy = dy.coerceIn(-ProtocolLimits.MAX_POINTER_DELTA, ProtocolLimits.MAX_POINTER_DELTA).toFloat()
    return ParseResult.Ok(if (type == "pointer") ClientMessage.Pointer(cx, cy) else ClientMessage.Scroll(cx, cy))
}

private fun parseClick(data: JsonObject): ParseResult {
    val button = data["button"].string()?.takeIf { it in POINTER_BUTTONS }
        ?: return bad("\"button\" must be one of ${POINTER_BUTTONS.joinToString(", ")}", "click")
    val stateRaw = data.optional("state")
    val state = (if (stateRaw == null) "click" else stateRaw.string()?.takeIf { it in CLICK_STATES })
        ?: return bad("\"state\" must be one of ${CLICK_STATES.joinToString(", ")}", "click")
    return ParseResult.Ok(ClientMessage.Click(button, state))
}

private fun parseTypeText(data: JsonObject): ParseResult {
    val text = data["text"].string()?.takeIf { it.isNotEmpty() && it.length <= ProtocolLimits.MAX_TYPE_TEXT }
        ?: return bad("\"text\" must be a string of 1..${ProtocolLimits.MAX_TYPE_TEXT} chars", "typeText")
    if (TYPE_TEXT_FORBIDDEN.containsMatchIn(text)) return bad("\"text\" must not contain control characters other than \\n and \\t", "typeText")
    return ParseResult.Ok(ClientMessage.TypeText(text))
}

private fun parseTypeKey(data: JsonObject): ParseResult {
    val key = data["key"].string()?.takeIf { it in KEY_NAMES && it !in MODIFIER_NAMES }
        ?: return bad("\"key\" must be a hotkey key name (not a modifier)", "typeKey")
    val modifiersRaw = data.optional("modifiers") ?: JsonArray(emptyList())
    val modifiers = (modifiersRaw as? JsonArray)?.map { it.string() }
    if (modifiers == null || modifiers.size > ProtocolLimits.MAX_TYPE_KEY_MODIFIERS || modifiers.any { it == null || it !in MODIFIER_NAMES } ||
        modifiers.toSet().size != modifiers.size
    ) {
        return bad("\"modifiers\" must be unique names from cmd, ctrl, alt, shift, win", "typeKey")
    }
    return ParseResult.Ok(ClientMessage.TypeKey(key, modifiers.filterNotNull()))
}

private fun parseCameraStatus(data: JsonObject): ParseResult {
    val streaming = data["streaming"].boolean() ?: return bad("\"streaming\" must be a boolean", "cameraStatus")
    val facing = data["facing"].string()?.takeIf { it in CAMERA_FACINGS } ?: return bad("\"facing\" must be one of ${CAMERA_FACINGS.joinToString(", ")}", "cameraStatus")
    return ParseResult.Ok(ClientMessage.CameraStatus(streaming, facing))
}

private const val MAX_ID_LENGTH = 256
private const val MAX_CODE_LENGTH = 32

// ---- JSON types as JavaScript's `typeof` sees them ----

private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement?.boolean(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun JsonElement?.number(): Double? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString || primitive.booleanOrNull != null || primitive.content == "null") return null
    return primitive.doubleOrNull
}

/** `String(v)` for a JS number: `2` not `2.0`. */
private fun formatNumber(v: Double): String = if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()

// ---- v1.6 relay (RELAY-ENDPOINT) ----

/** A relay message's content, checked as wire.ts `parseRelayMessage` (the computer's side). */
fun decodeRelayMessage(parsed: ParseResult.Relay): dev.youdroid.mobideck.protocol.relay.RelayParse =
    dev.youdroid.mobideck.protocol.relay.RelayCodec.decode(parsed.type, parsed.json, dev.youdroid.mobideck.protocol.relay.RelayRole.Computer)
