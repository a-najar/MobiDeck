package dev.youdroid.mobideck.desktop.server.images

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import okio.ByteString.Companion.toByteString

// Pure PNG checks for key images (PROTOCOL.md v1.1): PNG, at most 256×256 px, at most 512 KiB,
// addressed by the lowercase-hex SHA-256 of the exact bytes. Reference: desktop-companion/src/images/png.ts.

const val MAX_IMAGE_SIDE = 256
const val MAX_IMAGE_BYTES = 512 * 1024
const val IMAGE_MIME = "image/png"

private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
private const val IHDR_END = 24

data class PngSize(val width: Long, val height: Long)

fun sha256Hex(bytes: ByteArray): String = bytes.toByteString().sha256().hex()

fun hasPngSignature(bytes: ByteArray): Boolean =
    bytes.size >= PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] }

/** Width / height from the IHDR chunk, which the PNG spec requires to come first. */
fun readPngSize(bytes: ByteArray): PngSize? {
    if (!hasPngSignature(bytes) || bytes.size < IHDR_END) return null
    if (String(bytes, 12, 4, Charsets.ISO_8859_1) != "IHDR") return null
    return PngSize(bytes.uint32At(16), bytes.uint32At(20))
}

/** Why [bytes] is not a servable key image, or null when it is. */
fun checkKeyImage(bytes: ByteArray): String? {
    val size = readPngSize(bytes) ?: return "not a PNG"
    if (size.width < 1 || size.height < 1 || size.width > MAX_IMAGE_SIDE || size.height > MAX_IMAGE_SIDE) {
        return "PNG is ${size.width}×${size.height}, more than ${MAX_IMAGE_SIDE}×$MAX_IMAGE_SIDE"
    }
    if (bytes.size > MAX_IMAGE_BYTES) return "PNG is ${bytes.size} bytes, more than $MAX_IMAGE_BYTES"
    return null
}

/** Minimal encoder (RGBA8, no filtering), as png.ts `encodeRgbaPng`: tests and generated pictures. */
fun encodeRgbaPng(width: Int, height: Int, rgba: ByteArray): ByteArray {
    require(rgba.size == width * height * 4) { "rgba length does not match width × height × 4" }
    val ihdr = ByteArrayOutputStream().apply {
        writeUInt32(width.toLong())
        writeUInt32(height.toLong())
        write(8) // bit depth
        write(6) // colour type RGBA
        write(0)
        write(0)
        write(0)
    }.toByteArray()
    val raw = ByteArrayOutputStream()
    for (y in 0 until height) {
        raw.write(0) // filter: none
        raw.write(rgba, y * width * 4, width * 4)
    }
    val compressed = ByteArrayOutputStream().also { out ->
        DeflaterOutputStream(out, Deflater(Deflater.BEST_COMPRESSION)).use { it.write(raw.toByteArray()) }
    }.toByteArray()
    return ByteArrayOutputStream().apply {
        write(PNG_SIGNATURE)
        writeChunk("IHDR", ihdr)
        writeChunk("IDAT", compressed)
        writeChunk("IEND", ByteArray(0))
    }.toByteArray()
}

private fun ByteArray.uint32At(offset: Int): Long =
    ((this[offset].toLong() and 0xff) shl 24) or ((this[offset + 1].toLong() and 0xff) shl 16) or
        ((this[offset + 2].toLong() and 0xff) shl 8) or (this[offset + 3].toLong() and 0xff)

private fun ByteArrayOutputStream.writeUInt32(value: Long) {
    write(((value shr 24) and 0xff).toInt())
    write(((value shr 16) and 0xff).toInt())
    write(((value shr 8) and 0xff).toInt())
    write((value and 0xff).toInt())
}

private fun ByteArrayOutputStream.writeChunk(type: String, data: ByteArray) {
    writeUInt32(data.size.toLong())
    val typeBytes = type.toByteArray(Charsets.ISO_8859_1)
    write(typeBytes)
    write(data)
    val crc = CRC32().apply {
        update(typeBytes)
        update(data)
    }
    writeUInt32(crc.value)
}
