package dev.youdroid.mobideck.protocol.relay

/**
 * v1.6 MDX1 binary chunk frames (PROTOCOL.md "v1.6", protocol/v1.6-plan.md "Data"). Pure. Port of
 * desktop-companion/src/relay/codec.ts; `protocol/fixtures/mdx1/` keeps the two in step.
 *
 * ```
 * bytes 0..3    ASCII "MDX1"
 * bytes 4..19   transfer id, 16 raw UUID bytes
 * bytes 20..23  file index, u32 big-endian
 * bytes 24..31  offset in that file, u64 big-endian
 * bytes 32..    payload, 1..262144 bytes
 * ```
 */
object Mdx1 {
    const val HEADER_BYTES = 32
    const val MAX_PAYLOAD_BYTES = 256 * 1024

    /** The largest binary relay frame: header + one full chunk. */
    const val MAX_FRAME_BYTES = HEADER_BYTES + MAX_PAYLOAD_BYTES

    /** Largest offset a frame may carry: JavaScript's `Number.MAX_SAFE_INTEGER` (the reference's limit). */
    const val MAX_OFFSET = 9_007_199_254_740_991L

    /** Largest file index: u32. */
    const val MAX_INDEX = 0xFFFF_FFFFL

    // Reasons exactly as codec.ts words them (checked by the mdx1 fixtures in both suites).
    const val NOT_MDX1 = "not an MDX1 frame"
    const val SHORTER_THAN_HEADER = "MDX1 frame shorter than its header"
    const val NO_PAYLOAD = "MDX1 frame without payload"
    const val PAYLOAD_TOO_LARGE = "MDX1 payload over $MAX_PAYLOAD_BYTES bytes"
    const val OFFSET_OUT_OF_RANGE = "MDX1 offset out of range"

    private val MAGIC = byteArrayOf(0x4D, 0x44, 0x58, 0x31) // "MDX1"

    /** True when the frame starts with the MDX1 magic (it may still be malformed). */
    fun isRelayFrame(frame: ByteArray): Boolean = startsWithMagic(frame.size) { frame[it] }

    /** [isRelayFrame] over any byte container (the phone's zero-copy frames). */
    fun startsWithMagic(size: Int, byteAt: (Int) -> Byte): Boolean =
        size >= MAGIC.size && MAGIC.indices.all { byteAt(it) == MAGIC[it] }

    /**
     * Reads and checks the header. On success the payload is bytes [HEADER_BYTES] until `size`;
     * on failure the transfer id is reported when it could be read, so that transfer can be cancelled.
     */
    fun decodeHeader(size: Int, byteAt: (Int) -> Byte): Mdx1Decode {
        if (!startsWithMagic(size, byteAt)) return Mdx1Decode.Invalid(NOT_MDX1)
        if (size < HEADER_BYTES) return Mdx1Decode.Invalid(SHORTER_THAN_HEADER)
        val id = transferIdAt(byteAt)
        val payload = size - HEADER_BYTES
        if (payload < 1) return Mdx1Decode.Invalid(NO_PAYLOAD, id)
        if (payload > MAX_PAYLOAD_BYTES) return Mdx1Decode.Invalid(PAYLOAD_TOO_LARGE, id)
        val index = readUnsigned(byteAt, 20, 4)
        // u64: a set top bit reads as negative here, which is out of range as well.
        val offset = readUnsigned(byteAt, 24, 8)
        if (offset < 0 || offset > MAX_OFFSET) return Mdx1Decode.Invalid(OFFSET_OUT_OF_RANGE, id)
        return Mdx1Decode.Ok(Mdx1Header(id, index, offset, payload))
    }

    /** [decodeHeader] over a whole frame; the payload stays in [frame] (no copy). */
    fun decode(frame: ByteArray): Mdx1Decode = decodeHeader(frame.size) { frame[it] }

    /**
     * One frame for [payload] (1..[MAX_PAYLOAD_BYTES] bytes) of file [index] at [offset].
     * Throws [IllegalArgumentException] for anything [decode] would refuse, like `encodeChunk`.
     */
    fun encode(transferId: String, index: Long, offset: Long, payload: ByteArray, from: Int = 0, length: Int = payload.size - from): ByteArray {
        require(RelayWire.isTransferId(transferId)) { "not a lowercase UUID" }
        require(length in 1..MAX_PAYLOAD_BYTES) { "chunk payload must be 1..$MAX_PAYLOAD_BYTES bytes" }
        require(index in 0..MAX_INDEX) { "file index out of range" }
        require(offset in 0..MAX_OFFSET) { "offset out of range" }
        val frame = ByteArray(HEADER_BYTES + length)
        MAGIC.copyInto(frame, 0)
        uuidBytes(transferId).copyInto(frame, 4)
        writeUnsigned(frame, 20, 4, index)
        writeUnsigned(frame, 24, 8, offset)
        payload.copyInto(frame, HEADER_BYTES, from, from + length)
        return frame
    }

    /** The 16 raw bytes of a lowercase UUID. */
    fun uuidBytes(id: String): ByteArray {
        require(RelayWire.isTransferId(id)) { "not a lowercase UUID" }
        val hex = id.replace("-", "")
        return ByteArray(16) { i -> ((hexValue(hex[2 * i]) shl 4) or hexValue(hex[2 * i + 1])).toByte() }
    }

    private fun transferIdAt(byteAt: (Int) -> Byte): String = buildString(36) {
        for (i in 4 until 20) {
            if (i == 8 || i == 10 || i == 12 || i == 14) append('-')
            val b = byteAt(i).toInt()
            append(HEX[(b shr 4) and 0xF])
            append(HEX[b and 0xF])
        }
    }

    private fun readUnsigned(byteAt: (Int) -> Byte, from: Int, count: Int): Long {
        var value = 0L
        for (i in from until from + count) value = (value shl 8) or (byteAt(i).toLong() and 0xFF)
        return value
    }

    private fun writeUnsigned(frame: ByteArray, from: Int, count: Int, value: Long) {
        for (i in 0 until count) frame[from + i] = (value ushr (8 * (count - 1 - i))).toByte()
    }

    private fun hexValue(c: Char): Int = HEX.indexOf(c)

    private const val HEX = "0123456789abcdef"
}

/** Bytes 4..31 of an MDX1 frame, and how much payload follows. */
data class Mdx1Header(val transferId: String, val fileIndex: Long, val offset: Long, val payloadBytes: Int)

sealed interface Mdx1Decode {
    data class Ok(val header: Mdx1Header) : Mdx1Decode

    /** [reason] is one of the `Mdx1` reason constants; [transferId] when it could be read. */
    data class Invalid(val reason: String, val transferId: String? = null) : Mdx1Decode
}
