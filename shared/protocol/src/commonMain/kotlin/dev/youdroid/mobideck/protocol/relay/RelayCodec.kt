package dev.youdroid.mobideck.protocol.relay

import dev.youdroid.mobideck.protocol.relay.RelayMessage.ClipRequest
import dev.youdroid.mobideck.protocol.relay.RelayMessage.Peers
import dev.youdroid.mobideck.protocol.relay.RelayMessage.XferAccept
import dev.youdroid.mobideck.protocol.relay.RelayMessage.XferCancel
import dev.youdroid.mobideck.protocol.relay.RelayMessage.XferDone
import dev.youdroid.mobideck.protocol.relay.RelayMessage.XferEnd
import dev.youdroid.mobideck.protocol.relay.RelayMessage.XferOfferIn
import dev.youdroid.mobideck.protocol.relay.RelayMessage.XferOfferOut
import dev.youdroid.mobideck.protocol.relay.RelayMessage.XferProgress
import kotlin.math.floor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Typed v1.6 relay messages ⇄ JSON. Decoding is a port of wire.ts `parseRelayMessage` (shape and
 * types only: sizes, paths and totals are the receiver's job and answered with `xferCancel`, not
 * BAD_MESSAGE), with the reference's JavaScript number rules (non-negative safe integers).
 * Encoding writes the canonical form of `protocol/fixtures/relay-*`.
 */
object RelayCodec {
    /** JavaScript's `Number.MAX_SAFE_INTEGER`. */
    const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val REASON = Regex("^[A-Z_]{1,32}$")
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f]")

    /** Parses [text] (≤ 64 KiB) and decodes it for [role]. */
    fun decode(text: String, role: RelayRole): RelayParse {
        val data = RelayWire.parse(text) ?: return RelayParse.Invalid("not a JSON object of at most ${RelayWire.MAX_TEXT_CHARS} chars")
        val type = data.string("type")
        if (type == null || type !in RelayWire.MESSAGE_TYPES) return RelayParse.Invalid("not a relay message")
        return decode(type, data, role)
    }

    /** wire.ts `parseRelayMessage(type, data)`; [RelayRole.Phone] reads the computer → phone forms. */
    fun decode(type: String, data: JsonObject, role: RelayRole): RelayParse {
        when (type) {
            RelayWire.PEERS, RelayWire.CLIP_REQUEST -> {
                if (role == RelayRole.Phone) return RelayParse.Invalid("\"$type\" is only sent to computers")
                return if (type == RelayWire.PEERS) peers(data) else clipRequest(data)
            }
        }
        val id = data.string("id")
        if (id == null || !RelayWire.isTransferId(id)) return RelayParse.Invalid("\"id\" must be a lowercase UUID")
        val bad = { reason: String -> RelayParse.Invalid(reason, id) }
        return when (type) {
            RelayWire.OFFER -> offer(id, data, role, bad)
            RelayWire.ACCEPT -> {
                val list = data["resume"] as? JsonArray
                if (list == null || list.size > RelayWire.MAX_TRANSFER_FILES) return bad("\"resume\" must be an array")
                val resume = list.map { item ->
                    val entry = item as? JsonObject
                    val index = entry?.count("index", RelayWire.MAX_TRANSFER_FILES.toLong())
                    val offset = entry?.count("offset", MAX_SAFE_INTEGER)
                    if (index == null || offset == null) return bad("each resume entry needs integer \"index\" and \"offset\"")
                    ResumeOffset(index.toInt(), offset)
                }
                RelayParse.Ok(XferAccept(id, resume))
            }
            RelayWire.PROGRESS -> {
                val received = data.count("received", MAX_SAFE_INTEGER) ?: return bad("\"received\" must be a non-negative integer")
                RelayParse.Ok(XferProgress(id, received))
            }
            RelayWire.END -> {
                val list = data["sha256"] as? JsonArray
                val hashes = list?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                if (list == null || list.size > RelayWire.MAX_TRANSFER_FILES || hashes == null || hashes.any { it == null || !SHA256.matches(it) }) {
                    return bad("\"sha256\" must be an array of 64-char lowercase hex hashes")
                }
                RelayParse.Ok(XferEnd(id, hashes.map { it!! }))
            }
            RelayWire.DONE -> when (data.boolean("ok")) {
                true -> {
                    val saved = data.string("saved")
                    if (saved == null || saved.length > RelayWire.MAX_SAVED_CHARS || CONTROL.containsMatchIn(saved)) bad("\"saved\" must be a string")
                    else RelayParse.Ok(XferDone.Saved(id, saved))
                }
                false -> {
                    val reason = data.string("reason")
                    if (reason == null || !REASON.matches(reason)) bad("\"reason\" must be a reason code") else RelayParse.Ok(XferDone.Failed(id, reason))
                }
                null -> bad("\"ok\" must be true or false")
            }
            else -> { // CANCEL
                val reason = data.string("reason")
                if (reason == null || !REASON.matches(reason)) return bad("\"reason\" must be a reason code")
                when (val requestId = requestIdOf(data)) {
                    RequestId.Invalid -> bad("\"requestId\" must be a short string")
                    RequestId.Absent -> RelayParse.Ok(XferCancel(id, reason))
                    is RequestId.Present -> RelayParse.Ok(XferCancel(id, reason, requestId.value))
                }
            }
        }
    }

    fun encode(message: RelayMessage): String = toJson(message).toString()

    /** The canonical JSON object: `type` first, optional fields only when set. */
    fun toJson(message: RelayMessage): JsonObject = buildJsonObject {
        put("type", message.type)
        when (message) {
            is Peers -> put("peers", buildJsonArray { message.peers.forEach { add(peerJson(it)) } })
            is ClipRequest -> {
                put("requestId", message.requestId)
                put("to", message.to)
            }
            is XferOfferOut -> {
                put("id", message.id)
                put("to", message.to)
                offerFields(message)
            }
            is XferOfferIn -> {
                put("id", message.id)
                put("from", peerJson(message.from))
                offerFields(message)
            }
            is XferAccept -> {
                put("id", message.id)
                put("resume", buildJsonArray { message.resume.forEach { add(buildJsonObject { put("index", it.index); put("offset", it.offset) }) } })
            }
            is XferProgress -> {
                put("id", message.id)
                put("received", message.received)
            }
            is XferEnd -> {
                put("id", message.id)
                put("sha256", JsonArray(message.sha256.map(::JsonPrimitive)))
            }
            is XferDone.Saved -> {
                put("id", message.id)
                put("ok", true)
                put("saved", message.saved)
            }
            is XferDone.Failed -> {
                put("id", message.id)
                put("ok", false)
                put("reason", message.reason)
            }
            is XferCancel -> {
                put("id", message.id)
                put("reason", message.reason)
                message.requestId?.let { put("requestId", it) }
            }
        }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.offerFields(offer: RelayMessage.XferOffer) {
        put("purpose", offer.purpose.wire)
        put("files", buildJsonArray { offer.files.forEach { add(buildJsonObject { put("path", it.path); put("size", it.size) }) } })
        put("total", offer.total)
        offer.clip?.let { put("clip", buildJsonObject { put("kind", it.wire) }) }
        offer.requestId?.let { put("requestId", it) }
    }

    private fun peerJson(peer: WirePeer): JsonObject = buildJsonObject {
        put("id", peer.id)
        put("name", peer.name)
    }

    // ---- decoding helpers (wire.ts) ----

    private fun peers(data: JsonObject): RelayParse {
        val list = data["peers"] as? JsonArray
        if (list == null || list.size > RelayWire.MAX_PEERS) return RelayParse.Invalid("\"peers\" must be an array of at most ${RelayWire.MAX_PEERS} computers")
        val peers = mutableListOf<WirePeer>()
        for (item in list) {
            val peer = peer(item) ?: return RelayParse.Invalid("each peer needs a UUID \"id\" and a \"name\"")
            if (peers.none { it.id == peer.id }) peers += peer
        }
        return RelayParse.Ok(Peers(peers))
    }

    private fun clipRequest(data: JsonObject): RelayParse {
        val requestId = (requestIdOf(data) as? RequestId.Present)?.value
            ?: return RelayParse.Invalid("\"requestId\" must be a string of 1..${RelayWire.MAX_REQUEST_ID} chars")
        val to = data.string("to")
        if (to == null || !RelayWire.isServerId(to)) return RelayParse.Invalid("\"to\" must be a serverId")
        return RelayParse.Ok(ClipRequest(requestId, to.lowercase()))
    }

    private fun offer(id: String, data: JsonObject, role: RelayRole, bad: (String) -> RelayParse.Invalid): RelayParse {
        var from: WirePeer? = null
        var to: String? = null
        if (role == RelayRole.Computer) {
            from = peer(data["from"]) ?: return bad("\"from\" must be {\"id\": serverId, \"name\": string}")
        } else {
            to = data.string("to")?.takeIf(RelayWire::isServerId)?.lowercase() ?: return bad("\"to\" must be a serverId")
        }
        val purpose = XferPurpose.fromWire(data.string("purpose")) ?: return bad("\"purpose\" must be \"files\" or \"clipboard\"")
        val list = data["files"] as? JsonArray
        if (list == null || list.isEmpty()) return bad("\"files\" must be a non-empty array")
        val files = list.map { item ->
            val entry = item as? JsonObject
            val path = entry?.string("path")
            val size = entry?.count("size", MAX_SAFE_INTEGER)
            if (path == null || size == null) return bad("each file needs a string \"path\" and a non-negative integer \"size\"")
            XferFile(path, size)
        }
        val total = data.count("total", MAX_SAFE_INTEGER) ?: return bad("\"total\" must be a non-negative integer")
        var clip: ClipKind? = null
        if ("clip" in data) {
            clip = ClipKind.fromWire((data["clip"] as? JsonObject)?.string("kind")) ?: return bad("\"clip.kind\" must be \"text\" or \"image\"")
        }
        if (purpose == XferPurpose.Clipboard && clip == null) return bad("a clipboard offer needs \"clip\"")
        val requestId = when (val r = requestIdOf(data)) {
            RequestId.Invalid -> return bad("\"requestId\" must be a short string")
            RequestId.Absent -> null
            is RequestId.Present -> r.value
        }
        return RelayParse.Ok(
            if (from != null) XferOfferIn(id, from, purpose, files, total, clip, requestId)
            else XferOfferOut(id, to!!, purpose, files, total, clip, requestId),
        )
    }

    private fun peer(value: JsonElement?): WirePeer? {
        val record = value as? JsonObject ?: return null
        val id = record.string("id")
        val name = record.string("name")
        if (id == null || !RelayWire.isServerId(id)) return null
        if (name == null || name.isEmpty() || name.length > RelayWire.MAX_PEER_NAME || CONTROL.containsMatchIn(name)) return null
        return WirePeer(id.lowercase(), name)
    }

    private sealed interface RequestId {
        data object Absent : RequestId
        data object Invalid : RequestId
        data class Present(val value: String) : RequestId
    }

    /** Absent key = none; anything but a 1..128-char string without control characters (`null` too) = invalid. */
    private fun requestIdOf(data: JsonObject): RequestId {
        if ("requestId" !in data) return RequestId.Absent
        val value = data.string("requestId")
        if (value == null || value.isEmpty() || value.length > RelayWire.MAX_REQUEST_ID || CONTROL.containsMatchIn(value)) return RequestId.Invalid
        return RequestId.Present(value)
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.boolean(key: String): Boolean? {
        val p = this[key] as? JsonPrimitive ?: return null
        if (p.isString || p is JsonNull) return null
        return when (p.content) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    /** wire.ts `isCount`: a JSON number that is a safe integer in 0..[max] (`1.0` and `1e3` count). */
    private fun JsonObject.count(key: String, max: Long): Long? {
        val p = this[key] as? JsonPrimitive ?: return null
        if (p.isString || p is JsonNull) return null
        val content = p.content
        if (content == "true" || content == "false") return null
        val value = content.toLongOrNull() ?: content.toDoubleOrNull()?.let { d ->
            if (d.isNaN() || d.isInfinite() || d != floor(d) || d > MAX_SAFE_INTEGER.toDouble() || d < -MAX_SAFE_INTEGER.toDouble()) return null
            d.toLong()
        } ?: return null
        return value.takeIf { it in 0..max }
    }
}
