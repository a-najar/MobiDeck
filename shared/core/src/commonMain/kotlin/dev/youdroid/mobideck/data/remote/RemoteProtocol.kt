package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.ClientFeatures
import dev.youdroid.mobideck.domain.remote.WebcamRules
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import kotlin.io.encoding.Base64
import dev.youdroid.mobideck.domain.remote.codePointCount
import dev.youdroid.mobideck.domain.remote.offsetByCodePoints
import okio.ByteString.Companion.toByteString
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Wire format of MobiDeck protocol v1 — see `MobiDeck/protocol/PROTOCOL.md`. */
internal object RemoteProtocol {
    const val VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true // forward-compatible: newer companions may add fields
        classDiscriminator = "type"
        encodeDefaults = true
        explicitNulls = false // optional v1.4 fields (e.g. press.gesture) are left out, not sent as null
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
    /** [features] (v1.4): what this app can render; informational for the desktop. */
    @Serializable
    @SerialName("hello")
    data class Hello(
        val v: Int,
        val deviceId: String,
        val deviceName: String,
        val token: String,
        val features: List<String> = ClientFeatures.ALL,
    ) : ClientMessage

    @Serializable
    @SerialName("pair")
    data class Pair(
        val v: Int,
        val deviceId: String,
        val deviceName: String,
        val code: String,
        val features: List<String> = ClientFeatures.ALL,
    ) : ClientMessage

    /** [gesture] (v1.4): `hold` / `double`; null (left out) means tap. */
    @Serializable
    @SerialName("press")
    data class Press(val keyId: String, val requestId: String, val gesture: String? = null) : ClientMessage

    /** v1.4 (feature `profiles`). */
    @Serializable
    @SerialName("selectProfile")
    data class SelectProfile(val id: String) : ClientMessage

    /** v1.4 (feature `pointer`): relative move in logical px. */
    @Serializable
    @SerialName("pointer")
    data class Pointer(val dx: Float, val dy: Float) : ClientMessage

    /** v1.4 (feature `pointer`). */
    @Serializable
    @SerialName("scroll")
    data class Scroll(val dx: Float, val dy: Float) : ClientMessage

    /** v1.4 (feature `pointer`): button left|right|middle; state click|down|up. */
    @Serializable
    @SerialName("click")
    data class Click(val button: String, val state: String) : ClientMessage

    /** v1.4 (feature `keyboard`). */
    @Serializable
    @SerialName("typeText")
    data class TypeText(val text: String) : ClientMessage

    /** v1.4 (feature `keyboard`). */
    @Serializable
    @SerialName("typeKey")
    data class TypeKey(val key: String, val modifiers: List<String> = emptyList()) : ClientMessage

    /** v1.2: a strip slider moved. Throttled by the caller (≤ 20/s, final value always sent). */
    @Serializable
    @SerialName("slide")
    data class Slide(val id: String, val value: Float) : ClientMessage

    /** v1.5 (feature `camera`): this phone started / stopped streaming; facing is front|back. */
    @Serializable
    @SerialName("cameraStatus")
    data class CameraStatus(val streaming: Boolean, val facing: String) : ClientMessage

    /** v1.1: ask for the PNG behind a key's `image` hash. */
    @Serializable
    @SerialName("getImage")
    data class GetImage(val hash: String) : ClientMessage
}

@Serializable
internal sealed interface ServerMessage {
    /** [features] (v1.4) are decoded leniently — see [featureNames]. */
    @Serializable
    @SerialName("welcome")
    data class Welcome(
        val v: Int,
        val serverId: String,
        val serverName: String,
        val token: String? = null,
        val features: List<JsonElement> = emptyList(),
    ) : ServerMessage

    /** v1.4: replaces the advertised feature set. */
    @Serializable
    @SerialName("features")
    data class Features(val features: List<JsonElement> = emptyList()) : ServerMessage

    /** v1.4: key overrides; entries are decoded one by one (see KeyStateProtocol) so one bad entry is skipped. */
    @Serializable
    @SerialName("keyState")
    data class KeyState(val replace: Boolean = false, val keys: List<JsonElement> = emptyList()) : ServerMessage

    /** v1.4: the frontmost app on the computer maps to [pageId]. */
    @Serializable
    @SerialName("showPage")
    data class ShowPage(val pageId: String, val reason: String = "app", val app: String? = null) : ServerMessage

    /** v1.4: the desktop's profiles; replaces the previous list. */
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

    /** v1.5: what the Mac's camera consumers want; mapped (and clamped) by [toDomain]. */
    @Serializable
    @SerialName("cameraDemand")
    data class CameraDemandDto(
        val want: Boolean = false,
        val width: Int = CameraDemand.NONE.width,
        val height: Int = CameraDemand.NONE.height,
        val fps: Int = CameraDemand.NONE.fps,
    ) : ServerMessage

    /** v1.1: base64 PNG for a hash. Verified against the hash before use — see [verifiedImageBytes]. */
    @Serializable
    @SerialName("image")
    data class Image(val hash: String, val mime: String = "image/png", val data: String) : ServerMessage
}

@Serializable
internal data class ProfileDto(
    val name: String,
    val columns: Int,
    val rows: Int,
    val pages: List<PageDto>,
    /** v1.4: active profile id. */
    val id: JsonElement? = null,
)

@Serializable
internal data class PageDto(
    val id: String,
    val name: String,
    val keys: List<KeyDto> = emptyList(),
    /** v1.4: folder page. */
    val hidden: JsonElement? = null,
)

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
    // v1.4 — JsonElement so a malformed value drops the field, not the whole layout.
    val toggle: JsonElement? = null,
    val gestures: List<JsonElement> = emptyList(),
    val folder: JsonElement? = null,
    val back: JsonElement? = null,
)

private const val MAX_COLUMNS = 8
private const val MAX_ROWS = 6
private const val MAX_LABEL = 24
private const val MAX_GLYPH = 4
private val HEX_COLOR = Regex("^#[0-9A-Fa-f]{6}$")
private val IMAGE_HASH = Regex("^[0-9a-f]{64}$")
private val ICON_NAME = Regex("^[a-z0-9-]{1,32}$")
private val PAGE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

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
    val pageIds = pages.mapTo(HashSet()) { it.id }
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
                    .map { it.toDomain(pageIds) },
                hidden = page.hidden.isTrue(),
            )
        },
        id = id.stringOrNull()?.takeIf(PAGE_ID::matches),
    )
}

/** A folder key whose page isn't in this layout is ignored (PROTOCOL.md v1.4). */
private fun KeyDto.toDomain(pageIds: Set<String>) = RemoteKey(
    id = id,
    slot = slot,
    label = label.take(MAX_LABEL),
    glyph = glyph?.takeIf { it.isNotBlank() }?.let { takeGraphemes(it, MAX_GLYPH) },
    backgroundRgb = background.toRgbOrNull(),
    foregroundRgb = foreground.toRgbOrNull(),
    imageHash = image.validImageHash(),
    iconName = icon.validIconName(),
    isToggle = toggle.isTrue(),
    gestures = gestures.mapNotNull { it.stringOrNull()?.let(KeyGesture::fromWire) }.filterTo(HashSet()) { it != KeyGesture.Tap },
    folderPageId = folder.stringOrNull()?.takeIf { it in pageIds },
    isBack = back.isTrue(),
)

internal fun JsonElement?.isTrue(): Boolean = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true

internal fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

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
    bytes.toByteString().sha256().hex()

internal fun String?.toRgbOrNull(): Int? =
    this?.takeIf { HEX_COLOR.matches(it) }?.substring(1)?.toInt(16)

/** Truncates by code points so an emoji is never cut in half. */
internal fun takeGraphemes(text: String, max: Int): String {
    val count = text.codePointCount()
    return if (count <= max) text else text.substring(0, text.offsetByCodePoints(max))
}

private const val MIN_CAMERA_SIDE = 16
private const val MAX_CAMERA_WIDTH = 7680
private const val MAX_CAMERA_HEIGHT = 4320

/** v1.5: sizes are clamped to sane bounds and fps to the 30 fps the desktop accepts. */
internal fun ServerMessage.CameraDemandDto.toDomain() = CameraDemand(
    want = want,
    width = width.coerceIn(MIN_CAMERA_SIDE, MAX_CAMERA_WIDTH),
    height = height.coerceIn(MIN_CAMERA_SIDE, MAX_CAMERA_HEIGHT),
    fps = fps.coerceIn(1, WebcamRules.MAX_FPS),
)
