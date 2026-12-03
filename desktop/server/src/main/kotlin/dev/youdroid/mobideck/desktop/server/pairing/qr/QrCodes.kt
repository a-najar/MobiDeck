package dev.youdroid.mobideck.desktop.server.pairing.qr

import dev.youdroid.mobideck.desktop.server.pairing.QrEncoder
import dev.youdroid.mobideck.desktop.server.pairing.QrMatrix
import kotlin.math.abs
import kotlin.math.ceil

// v1.4 QR code for the pairing link (PROTOCOL.md "Pairing link"). Port of
// desktop-companion/src/profiles/qr.ts: a small, dependency-free QR Model 2 encoder — byte mode,
// error correction level M, versions 1–40, automatic mask choice. PURE: text in, modules out.
//
// Structure follows ISO/IEC 18004 (and the well-known reference layout of Project Nayuki's
// qrcodegen): data codewords → Reed–Solomon ECC per block → interleave → zig-zag placement → the
// mask with the lowest penalty → format and version information. The penalty rules are the
// reference's, line for line, so both companions pick the same mask and draw the same symbol.

/** qr.ts `QrCode`: [matrix] excludes the quiet zone ([QrMatrix.QUIET_ZONE] light modules per side). */
class QrCode(val version: Int, val mask: Int, val matrix: QrMatrix) {
    /** Modules per side (17 + 4 × version). */
    val size: Int get() = matrix.size

    /** Rows as "1"/"0" strings (dark/light), quiet zone excluded (qr.ts `qrRows`). */
    fun rows(): List<String> = (0 until size).map { y -> buildString { for (x in 0 until size) append(if (matrix.dark(x, y)) '1' else '0') } }
}

/** The pairing QR's [QrEncoder]: null when the text does not fit in version 40-M. */
object QrCodeEncoder : QrEncoder {
    override fun encode(text: String): QrMatrix? = QrCodes.encodeOrNull(text)?.matrix
}

object QrCodes {
    const val MIN_VERSION = 1
    const val MAX_VERSION = 40

    // Error correction level M, indexed by version (index 0 unused).
    private val ECC_CODEWORDS_PER_BLOCK_M = intArrayOf(
        -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
        28, 28, 28, 28, 28, 28, 28, 28, 28,
    )
    private val NUM_ERROR_CORRECTION_BLOCKS_M = intArrayOf(
        -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38,
        40, 43, 45, 47, 49,
    )

    /** Format information uses 2 bits for the level; M is 0b00. */
    private const val ECC_LEVEL_M_FORMAT_BITS = 0
    private const val MODE_BYTE = 0b0100
    private const val MASKS = 8
    private const val PAD_A = 0xEC
    private const val PAD_B = 0x11

    /** Encodes UTF-8 text. Throws [IllegalArgumentException] if it doesn't fit in version 40-M (2331 bytes). */
    fun encode(text: String): QrCode {
        val bytes = text.encodeToByteArray().map { it.toInt() and 0xFF }
        val version = (MIN_VERSION..MAX_VERSION).firstOrNull { dataBitsNeeded(bytes.size, it) <= numDataCodewords(it) * 8 }
            ?: throw IllegalArgumentException("text too long for a QR code (${bytes.size} bytes)")

        val bits = ArrayList<Int>()
        appendBits(bits, MODE_BYTE, 4)
        appendBits(bits, bytes.size, countBits(version))
        bytes.forEach { appendBits(bits, it, 8) }
        val capacity = numDataCodewords(version) * 8
        appendBits(bits, 0, minOf(4, capacity - bits.size)) // terminator
        appendBits(bits, 0, (8 - bits.size % 8) % 8)
        var pad = PAD_A
        while (bits.size < capacity) {
            appendBits(bits, pad, 8)
            pad = pad xor (PAD_A xor PAD_B)
        }
        val data = (bits.indices step 8).map { i -> (i until i + 8).fold(0) { acc, k -> (acc shl 1) or bits[k] } }

        val grid = QrGrid(version)
        grid.drawFunctionPatterns()
        grid.drawCodewords(addEccAndInterleave(data, version))

        var best = -1
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0 until MASKS) {
            grid.applyMask(mask)
            grid.drawFormatBits(mask)
            val penalty = grid.penaltyScore()
            if (penalty < bestPenalty) {
                best = mask
                bestPenalty = penalty
            }
            grid.applyMask(mask) // XOR again = undo
        }
        grid.applyMask(best)
        grid.drawFormatBits(best)
        return QrCode(version, best, grid.toMatrix())
    }

    /** [encode], or null when the text is too long. */
    fun encodeOrNull(text: String): QrCode? = try {
        encode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    internal fun countBits(version: Int): Int = if (version <= 9) 8 else 16

    private fun dataBitsNeeded(byteCount: Int, version: Int): Int = 4 + countBits(version) + byteCount * 8

    private fun appendBits(out: MutableList<Int>, value: Int, length: Int) {
        for (i in length - 1 downTo 0) out += (value ushr i) and 1
    }

    /** Modules available for data + ECC (everything but function patterns and format/version info). */
    internal fun numRawDataModules(version: Int): Int {
        var result = (16 * version + 128) * version + 64
        if (version >= 2) {
            val numAlign = version / 7 + 2
            result -= (25 * numAlign - 10) * numAlign - 55
            if (version >= 7) result -= 36
        }
        return result
    }

    internal fun numDataCodewords(version: Int): Int =
        numRawDataModules(version) / 8 - ECC_CODEWORDS_PER_BLOCK_M[version] * NUM_ERROR_CORRECTION_BLOCKS_M[version]

    internal data class BlockLayout(val numBlocks: Int, val eccPerBlock: Int, val rawCodewords: Int)

    /** Block layout for level M (also used by the test decoder). */
    internal fun blockLayout(version: Int) =
        BlockLayout(NUM_ERROR_CORRECTION_BLOCKS_M[version], ECC_CODEWORDS_PER_BLOCK_M[version], numRawDataModules(version) / 8)

    private fun addEccAndInterleave(data: List<Int>, version: Int): List<Int> {
        val (numBlocks, eccPerBlock, rawCodewords) = blockLayout(version)
        val numShortBlocks = numBlocks - rawCodewords % numBlocks
        val shortBlockLen = rawCodewords / numBlocks
        val divisor = reedSolomonDivisor(eccPerBlock)
        val blocks = ArrayList<List<Int>>()
        var k = 0
        for (i in 0 until numBlocks) {
            val dat = data.subList(k, k + shortBlockLen - eccPerBlock + if (i < numShortBlocks) 0 else 1).toMutableList()
            k += dat.size
            val ecc = reedSolomonRemainder(dat, divisor)
            if (i < numShortBlocks) dat += 0 // placeholder so all blocks have the same length
            blocks += dat + ecc
        }
        val result = ArrayList<Int>(rawCodewords)
        for (i in blocks[0].indices) {
            blocks.forEachIndexed { j, block ->
                // Skip the placeholder byte of short blocks.
                if (i != shortBlockLen - eccPerBlock || j >= numShortBlocks) result += block[i]
            }
        }
        return result
    }

    /** GF(2^8) multiplication modulo x^8 + x^4 + x^3 + x^2 + 1 (0x11D). */
    internal fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun reedSolomonDivisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        repeat(degree) {
            for (j in result.indices) {
                result[j] = gfMultiply(result[j], root)
                if (j + 1 < result.size) result[j] = result[j] xor result[j + 1]
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    private fun reedSolomonRemainder(data: List<Int>, divisor: IntArray): List<Int> {
        val result = ArrayDeque(List(divisor.size) { 0 })
        for (b in data) {
            val factor = b xor result.removeFirst()
            result.addLast(0)
            divisor.forEachIndexed { i, coef -> result[i] = result[i] xor gfMultiply(coef, factor) }
        }
        return result.toList()
    }

    internal fun alignmentPatternPositions(version: Int): List<Int> {
        if (version == 1) return emptyList()
        val size = version * 4 + 17
        val numAlign = version / 7 + 2
        val step = (version * 8 + numAlign * 3 + 5) / (numAlign * 4 - 4) * 2
        val result = mutableListOf(6)
        var pos = size - 7
        while (result.size < numAlign) {
            result.add(1, pos)
            pos -= step
        }
        return result
    }

    /** 15-bit format information (BCH-protected and XOR-masked) for level M and [mask]. */
    internal fun formatBits(mask: Int): Int {
        val data = (ECC_LEVEL_M_FORMAT_BITS shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        return ((data shl 10) or rem) xor 0x5412
    }

    internal fun maskInverts(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (x / 3 + y / 2) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
    }
}

/** qr.ts `Matrix`: the mutable module grid with the function-pattern bookkeeping. */
internal class QrGrid(val version: Int) {
    val size = version * 4 + 17
    private val modules = Array(size) { BooleanArray(size) }
    private val isFunction = Array(size) { BooleanArray(size) }

    fun dark(x: Int, y: Int): Boolean = modules[y][x]

    fun toMatrix(): QrMatrix = QrMatrix(size, BooleanArray(size * size) { modules[it / size][it % size] })

    private fun setFunction(x: Int, y: Int, dark: Boolean) {
        modules[y][x] = dark
        isFunction[y][x] = true
    }

    fun drawFunctionPatterns() {
        for (i in 0 until size) {
            setFunction(6, i, i % 2 == 0)
            setFunction(i, 6, i % 2 == 0)
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)
        val positions = QrCodes.alignmentPatternPositions(version)
        val n = positions.size
        for (i in 0 until n) {
            for (j in 0 until n) {
                // The three corners with finder patterns get no alignment pattern.
                if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue
                drawAlignment(positions[i], positions[j])
            }
        }
        drawFormatBits(0) // reserves the area; overwritten once the mask is chosen
        drawVersion()
    }

    private fun drawFinder(x: Int, y: Int) {
        for (dy in -4..4) {
            for (dx in -4..4) {
                val dist = maxOf(abs(dx), abs(dy))
                val xx = x + dx
                val yy = y + dy
                if (xx in 0 until size && yy in 0 until size) setFunction(xx, yy, dist != 2 && dist != 4)
            }
        }
    }

    private fun drawAlignment(x: Int, y: Int) {
        for (dy in -2..2) {
            for (dx in -2..2) setFunction(x + dx, y + dy, maxOf(abs(dx), abs(dy)) != 1)
        }
    }

    fun drawFormatBits(mask: Int) {
        val bits = QrCodes.formatBits(mask)
        for (i in 0..5) setFunction(8, i, bit(bits, i))
        setFunction(8, 7, bit(bits, 6))
        setFunction(8, 8, bit(bits, 7))
        setFunction(7, 8, bit(bits, 8))
        for (i in 9 until 15) setFunction(14 - i, 8, bit(bits, i))
        for (i in 0 until 8) setFunction(size - 1 - i, 8, bit(bits, i))
        for (i in 8 until 15) setFunction(8, size - 15 + i, bit(bits, i))
        setFunction(8, size - 8, true) // the "dark module"
    }

    private fun drawVersion() {
        if (version < 7) return
        var rem = version
        repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
        val bits = (version shl 12) or rem
        for (i in 0 until 18) {
            val dark = bit(bits, i)
            val a = size - 11 + i % 3
            val b = i / 3
            setFunction(a, b, dark)
            setFunction(b, a, dark)
        }
    }

    /** Visits the data modules in placement order (two-column zig-zag from the bottom right). */
    fun forEachDataModule(visit: (x: Int, y: Int) -> Unit) {
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5 // skip the vertical timing pattern
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunction[y][x]) visit(x, y)
                }
            }
            right -= 2
        }
    }

    fun drawCodewords(data: List<Int>) {
        var i = 0
        forEachDataModule { x, y ->
            // Remainder bits (when the data runs out) stay light.
            if (i < data.size * 8) modules[y][x] = bit(data[i ushr 3], 7 - (i and 7))
            i++
        }
    }

    fun applyMask(mask: Int) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!isFunction[y][x] && QrCodes.maskInverts(mask, x, y)) modules[y][x] = !modules[y][x]
            }
        }
    }

    fun penaltyScore(): Int {
        var result = 0
        // Rule 1: runs of ≥ 5 same-colour modules in a row/column. Rule 3: finder-like 1:1:3:1:1.
        for (horizontal in listOf(true, false)) {
            for (a in 0 until size) {
                var runColor = false
                var run = 0
                val line = BooleanArray(size)
                for (b in 0 until size) {
                    val dark = if (horizontal) modules[a][b] else modules[b][a]
                    line[b] = dark
                    if (b > 0 && dark == runColor) {
                        run++
                        if (run == 5) result += PENALTY_N1 else if (run > 5) result++
                    } else {
                        runColor = dark
                        run = 1
                    }
                }
                result += PENALTY_N3 * finderLikePatterns(line)
            }
        }
        // Rule 2: 2×2 blocks of one colour.
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y][x]
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) result += PENALTY_N2
            }
        }
        // Rule 4: balance of dark and light modules.
        val dark = modules.sumOf { row -> row.count { it } }
        val total = size * size
        val k = ceil(abs(dark * 20 - total * 10).toDouble() / total).toInt() - 1
        result += maxOf(0, k) * PENALTY_N4
        return result
    }

    private companion object {
        const val PENALTY_N1 = 3
        const val PENALTY_N2 = 3
        const val PENALTY_N3 = 40
        const val PENALTY_N4 = 10
        val FINDER_LIKE = booleanArrayOf(true, false, true, true, true, false, true)

        fun bit(value: Int, i: Int): Boolean = ((value ushr i) and 1) != 0

        /** Counts 1011101 patterns with 4 light modules on at least one side (outside the code is light). */
        fun finderLikePatterns(line: BooleanArray): Int {
            fun light(i: Int) = i < 0 || i >= line.size || !line[i]
            var count = 0
            for (i in 0..line.size - FINDER_LIKE.size) {
                if (FINDER_LIKE.indices.any { k -> line[i + k] != FINDER_LIKE[k] }) continue
                val before = (1..4).all { d -> light(i - d) }
                val after = (0..3).all { d -> light(i + FINDER_LIKE.size + d) }
                if (before || after) count++
            }
            return count
        }
    }
}
