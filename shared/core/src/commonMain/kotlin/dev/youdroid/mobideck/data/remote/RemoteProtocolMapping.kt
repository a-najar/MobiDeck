package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.WebcamRules
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import kotlin.io.encoding.Base64
import dev.youdroid.mobideck.domain.remote.codePointCount
import dev.youdroid.mobideck.domain.remote.offsetByCodePoints
import dev.youdroid.mobideck.protocol.KeyDto
import dev.youdroid.mobideck.protocol.ProfileDto
import dev.youdroid.mobideck.protocol.ServerMessage
import okio.ByteString.Companion.toByteString
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

// Phone-side mapping of the wire protocol (`:shared:protocol`) to the remote-deck domain. Defensive:
// the companion validates too, but the phone must never crash or draw outside the grid because of
// a bad value from the network.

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
