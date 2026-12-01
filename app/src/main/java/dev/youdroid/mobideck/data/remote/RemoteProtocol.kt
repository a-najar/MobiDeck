package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Wire format of MobiDeck protocol v1 — see `MobiDeck/protocol/PROTOCOL.md`. */
internal object RemoteProtocol {
    const val VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true // forward-compatible: newer companions may add fields
        classDiscriminator = "type"
        encodeDefaults = true
    }

    fun encode(message: ClientMessage): String = json.encodeToString(ClientMessage.serializer(), message)

    /** Null for anything we can't understand (unknown type, malformed JSON) — callers ignore it. */
    fun decode(text: String): ServerMessage? = try {
        json.decodeFromString(ServerMessage.serializer(), text)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Close codes from PROTOCOL.md, used when the socket closes before an `error` frame arrives. */
    fun errorCodeForClose(code: Int): String? = when (code) {
        4001 -> "NOT_AUTHENTICATED"
        4002 -> "UNSUPPORTED_VERSION"
        4003 -> "PAIRING_REQUIRED"
        4004 -> "BAD_CODE"
        4005 -> "TOO_MANY_ATTEMPTS"
        else -> null
    }
}

@Serializable
internal sealed interface ClientMessage {
    @Serializable
    @SerialName("hello")
    data class Hello(val v: Int, val deviceId: String, val deviceName: String, val token: String) : ClientMessage

    @Serializable
    @SerialName("pair")
    data class Pair(val v: Int, val deviceId: String, val deviceName: String, val code: String) : ClientMessage

    @Serializable
    @SerialName("press")
    data class Press(val keyId: String, val requestId: String) : ClientMessage

    /** v1.2: a strip slider moved. Throttled by the caller (≤ 20/s, final value always sent). */
    @Serializable
    @SerialName("slide")
    data class Slide(val id: String, val value: Float) : ClientMessage

    /** v1.1: ask for the PNG behind a key's `image` hash. */
    @Serializable
    @SerialName("getImage")
    data class GetImage(val hash: String) : ClientMessage
}

@Serializable
internal sealed interface ServerMessage {
    @Serializable
    @SerialName("welcome")
    data class Welcome(val v: Int, val serverId: String, val serverName: String, val token: String? = null) : ServerMessage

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

    /** v1.2: the Touch Bar–style strip; replaces the previous one. Mapped by [toDomain] in StripProtocol. */
    @Serializable
    @SerialName("strip")
    data class Strip(
        val app: StripAppDto? = null,
        val escape: JsonElement? = null,
        val items: List<JsonElement> = emptyList(),
        val controls: List<JsonElement> = emptyList(),
        val functionKeys: Boolean = false,
    ) : ServerMessage

    /** v1.2: authoritative slider value (after a `slide`, or changed on the computer). */
    @Serializable
    @SerialName("sliderValue")
    data class SliderValue(val id: String, val value: Float) : ServerMessage

    /** v1.1: base64 PNG for a hash. Verified against the hash before use — see [verifiedImageBytes]. */
    @Serializable
    @SerialName("image")
    data class Image(val hash: String, val mime: String = "image/png", val data: String) : ServerMessage
}

@Serializable
internal data class ProfileDto(val name: String, val columns: Int, val rows: Int, val pages: List<PageDto>)

@Serializable
internal data class PageDto(val id: String, val name: String, val keys: List<KeyDto> = emptyList())

@Serializable
internal data class KeyDto(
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
)

private const val MAX_COLUMNS = 8
private const val MAX_ROWS = 6
private const val MAX_LABEL = 24
private const val MAX_GLYPH = 4
private val HEX_COLOR = Regex("^#[0-9A-Fa-f]{6}$")
private val IMAGE_HASH = Regex("^[0-9a-f]{64}$")
private val ICON_NAME = Regex("^[a-z0-9-]{1,32}$")

/** PROTOCOL.md v1.1: images are at most 512 KiB decoded. */
internal const val MAX_IMAGE_BYTES = 512 * 1024

/**
 * Maps the wire profile to the domain, defensively: the companion validates too, but the phone
 * must never crash or draw outside the grid because of a bad config.
 */
internal fun ProfileDto.toDomain(): RemoteProfile {
    val safeColumns = columns.coerceIn(1, MAX_COLUMNS)
    val safeRows = rows.coerceIn(1, MAX_ROWS)
    val slots = safeColumns * safeRows
    return RemoteProfile(
        name = name,
        columns = safeColumns,
        rows = safeRows,
        pages = pages.map { page ->
            RemotePage(
                id = page.id,
                name = page.name,
                keys = page.keys
                    .filter { it.slot in 0 until slots }
                    .distinctBy { it.slot }
                    .map { it.toDomain() },
            )
        },
    )
}

private fun KeyDto.toDomain() = RemoteKey(
    id = id,
    slot = slot,
    label = label.take(MAX_LABEL),
    glyph = glyph?.takeIf { it.isNotBlank() }?.let { takeGraphemes(it, MAX_GLYPH) },
    backgroundRgb = background.toRgbOrNull(),
    foregroundRgb = foreground.toRgbOrNull(),
    imageHash = image.validImageHash(),
    iconName = icon.validIconName(),
)

internal fun String?.validImageHash(): String? = this?.takeIf { IMAGE_HASH.matches(it) }

/**
 * v1.3 icon names are kept whenever they are *well formed*, known to this build or not: the UI
 * resolves them (`deckSymbol`) and falls back to the glyph / label for names it doesn't know, so a
 * newer desktop can add icons without an app update breaking anything.
 */
internal fun String?.validIconName(): String? = this?.takeIf { ICON_NAME.matches(it) }

/**
 * Decodes an `image` message and returns its bytes only if they hash to [ServerMessage.Image.hash]
 * and fit the size limit. Anything else is dropped: the phone must never show a picture the
 * desktop didn't vouch for in the layout (content addressing makes that check free).
 */
@OptIn(ExperimentalEncodingApi::class)
internal fun ServerMessage.Image.verifiedImageBytes(): ByteArray? {
    if (!IMAGE_HASH.matches(hash) || mime != "image/png") return null
    val bytes = try {
        Base64.decode(data)
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (bytes.size > MAX_IMAGE_BYTES) return null
    return bytes.takeIf { sha256Hex(it) == hash }
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun String?.toRgbOrNull(): Int? =
    this?.takeIf { HEX_COLOR.matches(it) }?.substring(1)?.toInt(16)

/** Truncates by code points so an emoji is never cut in half. */
internal fun takeGraphemes(text: String, max: Int): String {
    val count = text.codePointCount(0, text.length)
    return if (count <= max) text else text.substring(0, text.offsetByCodePoints(0, max))
}
