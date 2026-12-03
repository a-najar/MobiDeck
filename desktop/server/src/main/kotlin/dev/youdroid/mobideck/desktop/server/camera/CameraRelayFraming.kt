// v1.5 camera: framing of the loopback link between the companion and the macOS Camera Extension
// (PROTOCOL.md "Companion ↔ camera extension"); port of desktop-companion/src/camera/relay-framing.ts.
// Pure: no sockets. Golden vectors in protocol/fixtures/camera-relay/ are checked by both this
// module's CameraRelayFramingTest and desktop-companion/src/camera/relay-framing-fixtures.test.ts.
//
//   [1 byte type][4-byte big-endian payload length][payload]
//
// Payloads larger than MAX_PAYLOAD_BYTES are a protocol violation: the reader of such a header must
// close the connection rather than buffer it.
package dev.youdroid.mobideck.desktop.server.camera

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** Frame types of the extension link (relay-framing.ts `RelayFrameType`). Unknown types are ignored by readers. */
object CameraRelayFrameType {
    /** companion → extension: one JPEG frame, forwarded byte for byte from the phone. */
    const val JPEG = 0x01

    /** companion → extension: UTF-8 JSON control (`{"hello":"mobideck","v":1}`, `{"source":…}`). */
    const val CONTROL = 0x02

    /** extension → companion: UTF-8 JSON `{"want","width","height","fps"}`. */
    const val DEMAND = 0x10
}

/** One frame; equality compares the payload bytes. */
class CameraRelayFrame(val type: Int, val payload: ByteArray) {
    override fun equals(other: Any?): Boolean = other is CameraRelayFrame && other.type == type && other.payload.contentEquals(payload)

    override fun hashCode(): Int = 31 * type + payload.contentHashCode()

    override fun toString(): String = "CameraRelayFrame(type=0x${type.toString(16)}, ${payload.size} bytes)"
}

/** A header announcing more than the allowed payload (`RelayFramingError`): close the connection. */
class CameraRelayFramingException(message: String) : RuntimeException(message)

object CameraRelayFraming {
    const val HEADER_BYTES = 5
    const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024
    const val PROTOCOL_VERSION = 1

    // Generous sanity bounds for what a camera consumer may ask for; anything outside is clamped.
    private const val MIN_SIDE = 16
    private const val MAX_WIDTH = 7680
    private const val MAX_HEIGHT = 4320

    private val json = Json

    /** Just the 5-byte header, so a large payload can be written without copying it. */
    fun header(type: Int, payloadBytes: Int): ByteArray {
        if (payloadBytes > MAX_PAYLOAD_BYTES) throw CameraRelayFramingException("Relay payload of $payloadBytes bytes exceeds $MAX_PAYLOAD_BYTES")
        return byteArrayOf(
            type.toByte(),
            (payloadBytes ushr 24).toByte(),
            (payloadBytes ushr 16).toByte(),
            (payloadBytes ushr 8).toByte(),
            payloadBytes.toByte(),
        )
    }

    fun encode(type: Int, payload: ByteArray): ByteArray = header(type, payload.size) + payload

    /** A CONTROL frame; the JSON is compact with keys in insertion order (as `JSON.stringify`). */
    fun encodeControl(message: JsonObject): ByteArray =
        encode(CameraRelayFrameType.CONTROL, json.encodeToString(JsonObject.serializer(), message).encodeToByteArray())

    /** `{"hello":"mobideck","v":1}`: the first frame after connecting. */
    fun hello(): ByteArray = encodeControl(JsonObject(mapOf("hello" to JsonPrimitive("mobideck"), "v" to JsonPrimitive(PROTOCOL_VERSION))))

    /** `{"source":"<phone name>"}` or `{"source":null}`. */
    fun source(name: String?): ByteArray = encodeControl(JsonObject(mapOf("source" to JsonPrimitive(name))))

    /**
     * Parses a DEMAND payload. `fps` is capped at [CameraLimits.MAX_CAMERA_FPS]; missing / invalid sizes
     * fall back to [defaults]; a payload without a boolean `want` (or not a JSON object) is null.
     */
    fun parseDemand(payload: ByteArray, defaults: CameraDemand = CameraDemand.NONE): CameraDemand? {
        val raw = try {
            json.parseToJsonElement(payload.decodeToString()) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val want = (raw["want"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
        return CameraDemand(
            want = want,
            width = boundedInt(raw["width"], MIN_SIDE, MAX_WIDTH) ?: defaults.width,
            height = boundedInt(raw["height"], MIN_SIDE, MAX_HEIGHT) ?: defaults.height,
            fps = boundedInt(raw["fps"], 1, CameraLimits.MAX_CAMERA_FPS) ?: defaults.fps,
        )
    }

    /** A JSON number (not a string), rounded as JS `Math.round` (half up), clamped to [min]..[max]. */
    private fun boundedInt(value: Any?, min: Int, max: Int): Int? {
        val primitive = value as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        val number = primitive.doubleOrNull?.takeIf { it.isFinite() } ?: return null
        return Math.floor(number + 0.5).coerceIn(min.toDouble(), max.toDouble()).toInt()
    }
}

/**
 * Incremental reader for a byte stream (`createRelayDecoder`). [push] throws
 * [CameraRelayFramingException] as soon as a header announces more than [maxPayloadBytes], before
 * the payload arrives. Not thread-safe: one per connection, fed by its read loop.
 */
class CameraRelayDecoder(private val maxPayloadBytes: Int = CameraRelayFraming.MAX_PAYLOAD_BYTES) {
    private var buffered = ByteArray(INITIAL_CAPACITY)
    private var start = 0
    private var end = 0

    fun push(chunk: ByteArray, offset: Int = 0, length: Int = chunk.size - offset): List<CameraRelayFrame> {
        append(chunk, offset, length)
        val frames = ArrayList<CameraRelayFrame>(1)
        while (end - start >= CameraRelayFraming.HEADER_BYTES) {
            val size = readLength(start + 1)
            if (size < 0 || size > maxPayloadBytes) {
                throw CameraRelayFramingException("Relay payload of ${size.toUInt()} bytes exceeds $maxPayloadBytes")
            }
            val frameEnd = start + CameraRelayFraming.HEADER_BYTES + size
            if (end < frameEnd) break
            frames += CameraRelayFrame(buffered[start].toInt() and 0xFF, buffered.copyOfRange(start + CameraRelayFraming.HEADER_BYTES, frameEnd))
            start = frameEnd
        }
        if (start == end) {
            start = 0
            end = 0
            // A large payload is not kept for the connection's life (Node's decoder lets it go too).
            if (buffered.size > INITIAL_CAPACITY) buffered = ByteArray(INITIAL_CAPACITY)
        }
        return frames
    }

    /** Tests: the current buffer size. */
    internal val capacity: Int get() = buffered.size

    private fun readLength(at: Int): Int =
        ((buffered[at].toInt() and 0xFF) shl 24) or
            ((buffered[at + 1].toInt() and 0xFF) shl 16) or
            ((buffered[at + 2].toInt() and 0xFF) shl 8) or
            (buffered[at + 3].toInt() and 0xFF)

    private fun append(chunk: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        if (end + length > buffered.size) {
            val live = end - start
            val target = if (live + length > buffered.size) ByteArray(maxOf(buffered.size * 2, live + length)) else buffered
            buffered.copyInto(target, 0, start, end)
            buffered = target
            start = 0
            end = live
        }
        chunk.copyInto(buffered, end, offset, offset + length)
        end += length
    }

    private companion object {
        const val INITIAL_CAPACITY = 64 * 1024
    }
}
