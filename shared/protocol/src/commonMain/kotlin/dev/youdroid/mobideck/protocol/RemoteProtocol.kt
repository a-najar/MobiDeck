package dev.youdroid.mobideck.protocol

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * JSON codec of MobiDeck protocol v1 — see `MobiDeck/protocol/PROTOCOL.md` (normative).
 *
 * Symmetric: the phone encodes [ClientMessage]s and decodes [ServerMessage]s; the desktop server
 * does the reverse. Decoding is *structural* only (shape and JSON types); the server's semantic
 * validation (UUIDs, lengths, vocabularies, clamping) lives on the server, the phone's defensive
 * mapping to its domain lives in `:shared:core`.
 *
 * On the wire, an optional field that is `null` and one that is absent mean the same thing.
 */
object RemoteProtocol {
    const val VERSION = 1

    /** Default WebSocket port (path `/`). */
    const val DEFAULT_PORT = 7710

    private val json = Json {
        ignoreUnknownKeys = true // forward-compatible: newer peers may add fields
        classDiscriminator = "type"
        encodeDefaults = true
        explicitNulls = false // optional fields (e.g. press.gesture, welcome.token) are left out, not sent as null
    }

    /** Client role: a message to send to the desktop. */
    fun encode(message: ClientMessage): String = json.encodeToString(ClientMessage.serializer(), message)

    /** Server role: a message to send to the phone. */
    fun encode(message: ServerMessage): String = json.encodeToString(ServerMessage.serializer(), message)

    /** Client role. Null for anything we can't understand (unknown type, malformed JSON) — callers ignore it. */
    fun decode(text: String): ServerMessage? = decodeOrNull { json.decodeFromString(ServerMessage.serializer(), text) }

    /**
     * Server role. Null for an unknown type or a structurally malformed message. The server still has
     * to validate field contents (PROTOCOL.md) before acting, and report `BAD_MESSAGE` itself.
     */
    fun decodeClient(text: String): ClientMessage? = decodeOrNull { json.decodeFromString(ClientMessage.serializer(), text) }

    private inline fun <T> decodeOrNull(block: () -> T): T? = try {
        block()
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Close codes from PROTOCOL.md, used when the socket closes before an `error` frame arrives. */
    fun errorCodeForClose(code: Int): String? = when (code) {
        CloseCodes.NOT_AUTHENTICATED -> ErrorCodes.NOT_AUTHENTICATED
        CloseCodes.UNSUPPORTED_VERSION -> ErrorCodes.UNSUPPORTED_VERSION
        CloseCodes.PAIRING_REQUIRED -> ErrorCodes.PAIRING_REQUIRED
        CloseCodes.BAD_CODE -> ErrorCodes.BAD_CODE
        CloseCodes.TOO_MANY_ATTEMPTS -> ErrorCodes.TOO_MANY_ATTEMPTS
        else -> null
    }
}

/** `error.code` values (PROTOCOL.md). */
object ErrorCodes {
    const val UNSUPPORTED_VERSION = "UNSUPPORTED_VERSION"
    const val PAIRING_REQUIRED = "PAIRING_REQUIRED"
    const val BAD_CODE = "BAD_CODE"
    const val TOO_MANY_ATTEMPTS = "TOO_MANY_ATTEMPTS"
    const val NOT_AUTHENTICATED = "NOT_AUTHENTICATED"
    const val BAD_MESSAGE = "BAD_MESSAGE"
    const val UNKNOWN_KEY = "UNKNOWN_KEY"
    const val RATE_LIMITED = "RATE_LIMITED"
    const val UNKNOWN_IMAGE = "UNKNOWN_IMAGE"

    /** v1.4: a client message whose feature the server doesn't currently advertise. */
    const val FEATURE_DISABLED = "FEATURE_DISABLED"

    /** v1.4: `selectProfile` with an unknown id. */
    const val UNKNOWN_PROFILE = "UNKNOWN_PROFILE"
}

/** WebSocket close codes (PROTOCOL.md). */
object CloseCodes {
    const val FRAME_TOO_LARGE = 1009
    const val NOT_AUTHENTICATED = 4001
    const val UNSUPPORTED_VERSION = 4002
    const val PAIRING_REQUIRED = 4003
    const val BAD_CODE = 4004
    const val TOO_MANY_ATTEMPTS = 4005
}

/** v1.4 feature names a server may advertise in `welcome` / `features`. */
object ServerFeatureNames {
    const val GESTURES = "gestures"
    const val PROFILES = "profiles"
    const val POINTER = "pointer"
    const val KEYBOARD = "keyboard"
    const val CAMERA = "camera"
    const val RELAY = "relay"

    val ALL: List<String> = listOf(GESTURES, PROFILES, POINTER, KEYBOARD, CAMERA, RELAY)
}
