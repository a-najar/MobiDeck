package dev.youdroid.mobideck.protocol

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Desktop → phone messages (PROTOCOL.md). Lists whose entries a newer desktop may extend
 * (features, key states, profiles, strip items) are kept as [JsonElement]s so the phone can map
 * them entry by entry and skip a bad one; the server builds them with [ServerMessages].
 */
@Serializable
sealed interface ServerMessage {
    /** [features] (v1.4) are decoded leniently by the phone. [token] is only present right after pairing. */
    @Serializable
    @SerialName("welcome")
    data class Welcome(
        val v: Int,
        val serverId: String,
        val serverName: String,
        val token: String? = null,
        val features: List<JsonElement> = emptyList(),
    ) : ServerMessage {
        override fun toString(): String =
            "Welcome(v=$v, serverId=$serverId, serverName=$serverName, token=${if (token == null) "null" else "******"}, features=$features)"
    }

    /** v1.4: replaces the advertised feature set. */
    @Serializable
    @SerialName("features")
    data class Features(val features: List<JsonElement> = emptyList()) : ServerMessage

    /** v1.4: key overrides (see [WireKeyState]); `replace` is only sent when true. */
    @Serializable
    @SerialName("keyState")
    data class KeyState(
        @EncodeDefault(EncodeDefault.Mode.NEVER) val replace: Boolean = false,
        val keys: List<JsonElement> = emptyList(),
    ) : ServerMessage

    /** v1.4: the frontmost app on the computer maps to [pageId]. */
    @Serializable
    @SerialName("showPage")
    data class ShowPage(val pageId: String, val reason: String = "app", val app: String? = null) : ServerMessage

    /** v1.4: the desktop's profiles (see [WireProfileSummary]); replaces the previous list. */
    @Serializable
    @SerialName("profiles")
    data class Profiles(val active: String, val profiles: List<JsonElement> = emptyList()) : ServerMessage

    @Serializable
    @SerialName("layout")
    data class Layout(val profile: ProfileDto) : ServerMessage

    @Serializable
    @SerialName("pressResult")
    data class PressResultDto(
        val requestId: String,
        val keyId: String,
        val ok: Boolean,
        val message: String? = null,
    ) : ServerMessage

    @Serializable
    @SerialName("error")
    data class Error(val code: String, val message: String = "") : ServerMessage

    /**
     * v1.2: the Touch Bar–style strip; replaces the previous one. Items are raw JSON objects by `kind`.
     * [app] and [escape] are sent as an explicit `null` when there is none (PROTOCOL.md); read the
     * app with [appOrNull], build a strip with [ServerMessages.strip].
     */
    @Serializable
    @SerialName("strip")
    data class Strip(
        val app: JsonElement = JsonNull,
        val escape: JsonElement = JsonNull,
        val items: List<JsonElement> = emptyList(),
        val controls: List<JsonElement> = emptyList(),
        val functionKeys: Boolean = false,
    ) : ServerMessage {
        /** The app context, or null when absent, `null` or malformed. */
        fun appOrNull(): StripAppDto? = (app as? JsonObject)?.let { obj ->
            StripAppDto(
                name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty(),
                image = (obj["image"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
            )
        }
    }

    /** v1.2: authoritative slider value (after a `slide`, or changed on the computer). */
    @Serializable
    @SerialName("sliderValue")
    data class SliderValue(val id: String, val value: Float) : ServerMessage

    /** v1.5: what the Mac's camera consumers want. Defaults = nobody wants it, 1280×720 @ 30. */
    @Serializable
    @SerialName("cameraDemand")
    data class CameraDemandDto(
        val want: Boolean = false,
        val width: Int = ServerMessages.DEFAULT_CAMERA_WIDTH,
        val height: Int = ServerMessages.DEFAULT_CAMERA_HEIGHT,
        val fps: Int = ServerMessages.DEFAULT_CAMERA_FPS,
    ) : ServerMessage

    /** v1.1: base64 PNG for a hash. The phone verifies it against the hash before use. */
    @Serializable
    @SerialName("image")
    data class Image(val hash: String, val mime: String = "image/png", val data: String) : ServerMessage

}

@Serializable
data class ProfileDto(
    val name: String,
    val columns: Int,
    val rows: Int,
    val pages: List<PageDto>,
    /** v1.4: active profile id. */
    val id: JsonElement? = null,
)

@Serializable
data class PageDto(
    val id: String,
    val name: String,
    val keys: List<KeyDto> = emptyList(),
    /** v1.4: folder page (`true`; left out otherwise). */
    val hidden: JsonElement? = null,
)

@Serializable
data class KeyDto(
    val id: String,
    val slot: Int,
    val label: String = "",
    val glyph: String? = null,
    val background: String? = null,
    val foreground: String? = null,
    /** v1.1: SHA-256 (hex) of the key's PNG; fetch with `getImage`. */
    val image: String? = null,
    /** v1.3: a named, client-drawn icon (kebab-case), e.g. `play-pause`. */
    val icon: String? = null,
    // v1.4 — JsonElement so a malformed value drops the field on the phone, not the whole layout.
    val toggle: JsonElement? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val gestures: List<JsonElement> = emptyList(),
    val folder: JsonElement? = null,
    val back: JsonElement? = null,
)

/** `strip.app`: the frontmost app's name and optional icon hash. */
@Serializable
data class StripAppDto(val name: String = "", val image: String? = null)
