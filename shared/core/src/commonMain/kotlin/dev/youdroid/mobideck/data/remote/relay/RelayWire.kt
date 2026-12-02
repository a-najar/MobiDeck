package dev.youdroid.mobideck.data.remote.relay

import dev.youdroid.mobideck.domain.remote.RelayFrame
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okio.ByteString

/** v1.6 relay wire format (protocol/v1.6-plan.md): JSON control messages and MDX1 data frames. */
internal object RelayWire {
    const val OFFER = "xferOffer"
    const val ACCEPT = "xferAccept"
    const val PROGRESS = "xferProgress"
    const val END = "xferEnd"
    const val DONE = "xferDone"
    const val CANCEL = "xferCancel"

    /** Messages a computer sends that the phone routes. Anything else stays with the deck protocol. */
    val INBOUND_TYPES = setOf(OFFER, ACCEPT, PROGRESS, END, DONE, CANCEL)

    /** Every relay JSON message is at most 64 KiB. */
    const val MAX_TEXT_CHARS = 64 * 1024

    const val HEADER_BYTES = 32
    const val MAX_PAYLOAD_BYTES = 256 * 1024
    private val MAGIC = byteArrayOf('M'.code.toByte(), 'D'.code.toByte(), 'X'.code.toByte(), '1'.code.toByte())

    private val TRANSFER_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    private val json = Json { ignoreUnknownKeys = true }

    /** Lowercase 36-char UUID, as the sending computer must choose it. */
    fun isTransferId(id: String?): Boolean = id != null && TRANSFER_ID.matches(id)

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

    /** Cheap check on the connection thread: is this text a relay message the router wants? */
    fun isRelayMessage(text: String): Boolean = parse(text)?.string("type") in INBOUND_TYPES

    fun startsWithMagic(frame: RelayFrame): Boolean =
        frame.size >= MAGIC.size && MAGIC.indices.all { frame[it] == MAGIC[it] }

    /** The 32-byte header of a data frame, or null if this isn't a well-formed MDX1 frame. */
    fun header(frame: RelayFrame): ChunkHeader? {
        if (frame.size <= HEADER_BYTES || frame.size > HEADER_BYTES + MAX_PAYLOAD_BYTES) return null
        if (!startsWithMagic(frame)) return null
        val id = buildString(36) {
            for (i in 4 until 20) {
                if (i == 8 || i == 10 || i == 12 || i == 14) append('-')
                append(HEX[(frame[i].toInt() shr 4) and 0xF])
                append(HEX[frame[i].toInt() and 0xF])
            }
        }
        val index = readUnsigned(frame, 20, 4)
        val offset = readUnsigned(frame, 24, 8)
        return ChunkHeader(id, index, offset, payloadBytes = frame.size - HEADER_BYTES)
    }

    private fun readUnsigned(frame: RelayFrame, from: Int, count: Int): Long {
        var value = 0L
        for (i in from until from + count) value = (value shl 8) or (frame[i].toLong() and 0xFF)
        return value
    }

    fun peers(peers: List<Pair<String, String>>): String = JsonObject(
        mapOf(
            "type" to JsonPrimitive("peers"),
            "peers" to JsonArray(peers.map { (id, name) -> JsonObject(mapOf("id" to JsonPrimitive(id), "name" to JsonPrimitive(name))) }),
        ),
    ).toString()

    fun clipRequest(requestId: String, to: String): String = JsonObject(
        mapOf("type" to JsonPrimitive("clipRequest"), "requestId" to JsonPrimitive(requestId), "to" to JsonPrimitive(to)),
    ).toString()

    fun cancel(id: String, reason: String): String = JsonObject(
        mapOf("type" to JsonPrimitive(CANCEL), "id" to JsonPrimitive(id), "reason" to JsonPrimitive(reason)),
    ).toString()

    /** The offer as the receiver gets it: `to` removed, `from` = the sending computer. */
    fun forwardedOffer(offer: JsonObject, fromId: String, fromName: String): String {
        val from = JsonObject(mapOf("id" to JsonPrimitive(fromId), "name" to JsonPrimitive(fromName)))
        return JsonObject(offer - "to" + ("from" to from)).toString()
    }

    private const val HEX = "0123456789abcdef"
}

/** Bytes 4..31 of an MDX1 frame. The payload is never read by the phone. */
internal data class ChunkHeader(val transferId: String, val fileIndex: Long, val offset: Long, val payloadBytes: Int)

/** A received WebSocket binary message; forwarding sends this same [ByteString], no copy. */
internal class SocketRelayFrame(val bytes: ByteString) : RelayFrame {
    override val size: Int get() = bytes.size
    override fun get(index: Int): Byte = bytes[index]
}

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
