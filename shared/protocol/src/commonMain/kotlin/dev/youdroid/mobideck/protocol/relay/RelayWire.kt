package dev.youdroid.mobideck.protocol.relay

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * v1.6 relay wire format (PROTOCOL.md "v1.6", protocol/v1.6-plan.md): names, limits and the raw
 * JSON helpers both roles use. Port of the constants of desktop-companion/src/relay/wire.ts.
 * Typed messages: [RelayMessage] / [RelayCodec]; binary chunks: [Mdx1].
 *
 * Moved here from `:shared:core` (phase 4) so the phone (router) and the desktop server
 * (sender / receiver) share one definition, checked by the golden fixtures.
 */
object RelayWire {
    const val FEATURE = "relay"

    const val PEERS = "peers"
    const val CLIP_REQUEST = "clipRequest"
    const val OFFER = "xferOffer"
    const val ACCEPT = "xferAccept"
    const val PROGRESS = "xferProgress"
    const val END = "xferEnd"
    const val DONE = "xferDone"
    const val CANCEL = "xferCancel"

    /** Every relay message type (wire.ts `RELAY_MESSAGE_TYPES`). */
    val MESSAGE_TYPES: Set<String> = setOf(PEERS, CLIP_REQUEST, OFFER, ACCEPT, PROGRESS, END, DONE, CANCEL)

    /** Messages a computer sends that the phone routes. Anything else stays with the deck protocol. */
    val INBOUND_TYPES: Set<String> = setOf(OFFER, ACCEPT, PROGRESS, END, DONE, CANCEL)

    // ---- limits (wire.ts) ----

    /** Every relay JSON message is at most 64 KiB. */
    const val MAX_TEXT_CHARS = 64 * 1024
    const val HEADER_BYTES = Mdx1.HEADER_BYTES
    const val MAX_PAYLOAD_BYTES = Mdx1.MAX_PAYLOAD_BYTES
    const val MAX_RELAY_FRAME_BYTES = Mdx1.MAX_FRAME_BYTES

    /** The sender keeps at most this much sent beyond the receiver's last `xferProgress.received`. */
    const val SEND_WINDOW_BYTES = 4 * 1024 * 1024

    /** The receiver reports progress at least this often (and at the end). */
    const val PROGRESS_EVERY_BYTES = 1024 * 1024
    const val MAX_TRANSFER_BYTES = 2L * 1024 * 1024 * 1024
    const val MAX_TRANSFER_FILES = 1000
    const val MAX_PATH_COMPONENT_BYTES = 255
    const val MAX_PATH_BYTES = 1024
    const val DISK_HEADROOM_BYTES = 64L * 1024 * 1024
    const val MAX_CLIP_TEXT_BYTES = 16 * 1024 * 1024
    const val MAX_CLIP_IMAGE_BYTES = 64 * 1024 * 1024

    /** Sender, receiver and phone keep a dropped transfer this long. */
    const val RESUME_WINDOW_MS = 10 * 60 * 1000L

    /** Receiver partial data older than this is deleted on startup. */
    const val PARTIAL_MAX_AGE_MS = 24 * 60 * 60 * 1000L
    const val MAX_PEERS = 8
    const val MAX_PEER_NAME = 128
    const val MAX_REQUEST_ID = 128

    /** Longest `xferDone.saved`. */
    const val MAX_SAVED_CHARS = 1024

    const val CLIP_TEXT_NAME = "clipboard.txt"
    const val CLIP_IMAGE_NAME = "clipboard.png"

    // ---- reason codes ----

    const val CANCELLED = "CANCELLED"
    const val PEER_GONE = "PEER_GONE"
    const val TOO_LARGE = "TOO_LARGE"
    const val NO_SPACE = "NO_SPACE"
    const val BAD_PATH = "BAD_PATH"
    const val HASH_MISMATCH = "HASH_MISMATCH"
    const val DISABLED = "DISABLED"
    const val EMPTY_CLIPBOARD = "EMPTY_CLIPBOARD"
    const val UNSUPPORTED = "UNSUPPORTED"
    const val TIMEOUT = "TIMEOUT"
    const val ERROR = "ERROR"

    /** wire.ts `XFER_REASONS`, in its order. */
    val REASONS: List<String> = listOf(CANCELLED, PEER_GONE, TOO_LARGE, NO_SPACE, BAD_PATH, HASH_MISMATCH, DISABLED, EMPTY_CLIPBOARD, UNSUPPORTED, TIMEOUT, ERROR)

    /** Reason codes this version knows; anything else is treated as [ERROR] (wire.ts `knownReason`). */
    fun knownReason(reason: String): String = if (reason in REASONS) reason else ERROR

    // ---- identifiers ----

    private val TRANSFER_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val SERVER_ID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** Lowercase 36-char UUID, as the sending computer must choose it. */
    fun isTransferId(id: String?): Boolean = id != null && TRANSFER_ID.matches(id)

    /** A serverId: a UUID in any case (as `welcome` may send it). */
    fun isServerId(id: String?): Boolean = id != null && SERVER_ID.matches(id)

    // ---- raw JSON (the phone forwards messages as they came, unknown keys included) ----

    private val json = Json { ignoreUnknownKeys = true }

    /** Parses a JSON object, or null for anything malformed or over the size limit. */
    fun parse(text: String): JsonObject? {
        if (text.length > MAX_TEXT_CHARS) return null
        return try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Cheap check on the phone's connection thread: is this text a relay message the router wants? */
    fun isRelayMessage(text: String): Boolean =
        (parse(text)?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull in INBOUND_TYPES

    // ---- builders the phone sends (raw: the router's peers / ids are not re-validated) ----

    fun peers(peers: List<Pair<String, String>>): String = RelayCodec.encode(RelayMessage.Peers(peers.map { (id, name) -> WirePeer(id, name) }))

    fun clipRequest(requestId: String, to: String): String = RelayCodec.encode(RelayMessage.ClipRequest(requestId, to))

    fun cancel(id: String, reason: String, requestId: String? = null): String = RelayCodec.encode(RelayMessage.XferCancel(id, reason, requestId))

    /**
     * The offer as the receiver gets it: `to` removed, `from` = the sending computer. Raw, so fields
     * a newer computer added travel on unchanged.
     */
    fun forwardedOffer(offer: JsonObject, fromId: String, fromName: String): String {
        val from = JsonObject(mapOf("id" to JsonPrimitive(fromId), "name" to JsonPrimitive(fromName)))
        return JsonObject(offer - "to" + ("from" to from)).toString()
    }
}
