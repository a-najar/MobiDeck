package dev.youdroid.mobideck.desktop.server.pairing.qr

import dev.youdroid.mobideck.desktop.server.pairing.QrMatrix
import dev.youdroid.mobideck.protocol.PairingUri
import dev.youdroid.mobideck.protocol.buildPairingUri
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Port of desktop-companion/src/profiles/qr.test.ts. The encoder is checked by DECODING its output
// with a small independent reader: format info, unmasking, zig-zag reading, de-interleaving,
// Reed–Solomon syndromes (all must be zero) and byte-mode parsing. On top of the reference's
// cases, the symbols are compared with the TypeScript encoder's output (same version, mask and
// modules), so both companions draw the same code.
class QrCodesTest {
    private data class Format(val mask: Int, val level: Int)

    private fun readFormat(code: QrCode): Format {
        val m = code.matrix
        fun at(x: Int, y: Int) = if (m.dark(x, y)) 1 else 0
        // First copy, bit i at the positions the spec assigns (around the top-left finder).
        val coords = listOf(8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5, 8 to 7, 8 to 8, 7 to 8, 5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8)
        var bits = 0
        coords.forEachIndexed { i, (x, y) -> bits = bits or (at(x, y) shl i) }
        // Second copy must agree.
        var second = 0
        for (i in 0 until 8) second = second or (at(code.size - 1 - i, 8) shl i)
        for (i in 8 until 15) second = second or (at(8, code.size - 15 + i) shl i)
        assertEquals(bits, second, "both format copies agree")
        val unmasked = bits xor 0x5412
        return Format(mask = (unmasked ushr 10) and 7, level = unmasked ushr 13)
    }

    /** α^i in GF(256). */
    private fun alphaPow(i: Int): Int {
        var x = 1
        repeat(i) { x = QrCodes.gfMultiply(x, 2) }
        return x
    }

    private fun syndromesAreZero(block: List<Int>, ecc: Int): Boolean = (0 until ecc).all { i ->
        val a = alphaPow(i)
        block.fold(0) { acc, c -> QrCodes.gfMultiply(acc, a) xor c } == 0 // Horner
    }

    private fun decode(code: QrCode): String {
        val (mask, level) = readFormat(code)
        assertEquals(0, level, "error correction level M")
        val reference = QrGrid(code.version)
        reference.drawFunctionPatterns()
        // Read the data modules in placement order, unmasking them.
        val bits = mutableListOf<Int>()
        reference.forEachDataModule { x, y ->
            bits += (if (code.matrix.dark(x, y)) 1 else 0) xor (if (QrCodes.maskInverts(mask, x, y)) 1 else 0)
        }
        val (numBlocks, eccPerBlock, rawCodewords) = QrCodes.blockLayout(code.version)
        val codewords = (0 until rawCodewords).map { c -> (0 until 8).fold(0) { acc, k -> (acc shl 1) or bits[c * 8 + k] } }

        val numShort = numBlocks - rawCodewords % numBlocks
        val shortLen = rawCodewords / numBlocks
        val blocks = List(numBlocks) { arrayOfNulls<Int>(shortLen + 1) }
        var k = 0
        for (i in 0..shortLen) {
            for (j in 0 until numBlocks) {
                if (i != shortLen - eccPerBlock || j >= numShort) blocks[j][i] = codewords[k++]
            }
        }
        val data = mutableListOf<Int>()
        blocks.forEachIndexed { j, block ->
            val full = (if (j < numShort) block.filterIndexed { i, _ -> i != shortLen - eccPerBlock } else block.toList()).map { it!! }
            assertTrue(syndromesAreZero(full, eccPerBlock), "block $j has valid Reed–Solomon ECC")
            data += full.subList(0, full.size - eccPerBlock)
        }

        val stream = data.flatMap { byte -> (7 downTo 0).map { s -> (byte ushr s) and 1 } }
        var p = 0
        fun take(n: Int): Int = (0 until n).fold(0) { v, _ -> (v shl 1) or stream[p++] }
        assertEquals(0b0100, take(4), "byte mode")
        val length = take(QrCodes.countBits(code.version))
        val bytes = ByteArray(length) { take(8).toByte() }
        return bytes.decodeToString()
    }

    @Test
    fun `GF(256) arithmetic matches the QR field (x^8+x^4+x^3+x^2+1)`() {
        assertEquals(0x1d, QrCodes.gfMultiply(0x02, 0x80))
        assertEquals(QrCodes.gfMultiply(0xca, 0x53), QrCodes.gfMultiply(0x53, 0xca))
        assertEquals(1, alphaPow(255))
        assertEquals(0x1d, alphaPow(8))
    }

    @Test
    fun `format information is a valid BCH(15,5) word for every mask`() {
        for (mask in 0 until 8) {
            var rem = QrCodes.formatBits(mask) xor 0x5412
            for (i in 14 downTo 10) if ((rem ushr i) and 1 != 0) rem = rem xor (0x537 shl (i - 10))
            assertEquals(0, rem, "mask $mask")
        }
    }

    @Test
    fun `uses the standard alignment pattern positions`() {
        assertEquals(emptyList(), QrCodes.alignmentPatternPositions(1))
        assertEquals(listOf(6, 18), QrCodes.alignmentPatternPositions(2))
        assertEquals(listOf(6, 22, 38), QrCodes.alignmentPatternPositions(7))
        assertEquals(listOf(6, 34, 60, 86, 112, 138), QrCodes.alignmentPatternPositions(32))
        assertEquals(listOf(6, 30, 58, 86, 114, 142, 170), QrCodes.alignmentPatternPositions(40))
    }

    @Test
    fun `has the level-M data capacities of the spec`() {
        // ISO/IEC 18004 table 9, level M: total codewords minus ECC codewords.
        val expected = mapOf(1 to 16, 2 to 28, 5 to 86, 7 to 124, 10 to 216, 20 to 1085 - 416, 40 to 3706 - 1372)
        expected.forEach { (version, codewords) -> assertEquals(codewords, QrCodes.numDataCodewords(version), "v$version") }
    }

    @Test
    fun `round-trips short, pairing-link, Unicode and multi-block payloads`() {
        val link = buildPairingUri(
            PairingUri(
                hosts = listOf("192.168.1.20", "10.0.0.5", "172.16.254.254", "studio-mac.local"),
                port = 7710,
                serverId = "8f1c2d3e-1111-4222-8333-944455556666",
                serverName = "Ünïcødé Studio ✓ — with a fairly long name to stretch it out",
                code = "012345",
            ),
        )
        for (text in listOf("", "hello", link, "x".repeat(300), "é".repeat(700))) {
            val code = QrCodes.encode(text)
            assertEquals(code.version * 4 + 17, code.size)
            assertEquals(text, decode(code), "v${code.version}")
        }
    }

    @Test
    fun `picks the smallest version that fits`() {
        assertEquals(1, QrCodes.encode("a".repeat(14)).version) // 16 codewords: 2 header bytes + 14
        assertEquals(2, QrCodes.encode("a".repeat(15)).version)
    }

    @Test
    fun `draws the finder patterns and the dark module`() {
        val code = QrCodes.encode("mobideck")
        val rows = code.rows()
        assertEquals("1111111", rows[0].substring(0, 7))
        assertEquals("1000001", rows[1].substring(0, 7))
        assertEquals("1011101", rows[3].substring(0, 7))
        assertEquals("1111111", rows[0].substring(code.size - 7))
        assertEquals('1', rows[code.size - 8][8])
    }

    @Test
    fun `rejects text beyond version 40-M (2331 bytes)`() {
        assertEquals(40, QrCodes.encode("x".repeat(2331)).version)
        assertFailsWith<IllegalArgumentException> { QrCodes.encode("x".repeat(2332)) }
        assertNull(QrCodeEncoder.encode("x".repeat(2332)))
        assertEquals(40, QrCodes.MAX_VERSION)
    }

    // ---- Kotlin-only: same symbols as the TypeScript encoder (output of qr.ts `qrRows`) ----------

    @Test
    fun `draws exactly the TypeScript companion's symbol`() {
        val mobideck = listOf(
            "111111100010001111111", "100000101001001000001", "101110101100001011101", "101110101010101011101",
            "101110100111101011101", "100000100100101000001", "111111101010101111111", "000000001101100000000",
            "100000101010111001110", "111000011000100001000", "100111110111011001010", "011011011110000111110",
            "001000100000011111000", "000000001011111010101", "111111100000101000010", "100000100001110111101",
            "101110100110100000001", "101110100100100010000", "101110100100001010111", "100000100100000001100",
            "111111101001010000010",
        )
        assertEquals(mobideck, QrCodes.encode("mobideck").rows())

        data class Expected(val text: String, val version: Int, val mask: Int, val sha256: String)
        val expected = listOf(
            Expected("mobideck", 1, 5, "eec063592f59d67d23d7dc512c35a4b177a702bdc94c43b1155ea92d33092aed"),
            Expected(
                "mobideck://pair?h=192.168.1.20&p=7710&id=8f1c2d3e-1111-4222-8333-944455556666&n=Studio%20Mac&c=012345",
                6,
                6,
                "94a005b688c20934dd2201d00e3bd42b6361b2894a9f4710377509bb63233b81",
            ),
            Expected("x".repeat(300), 13, 0, "a6c4c99a50e77d18b6ddfdcbd85fffbd3b4da81e4eabc96b030a3f559d2b7fbb"),
            Expected("é".repeat(700), 31, 2, "b3e0f5f2884be2b3370a33013cae2059c6b688068f77a61549ddc1c551b0540f"),
        )
        for (case in expected) {
            val code = QrCodes.encode(case.text)
            assertEquals(case.version to case.mask, code.version to code.mask, case.text.take(20))
            assertEquals(case.sha256, sha256(code.rows().joinToString("\n")), case.text.take(20))
        }
    }

    @Test
    fun `the encoder port hands the window the symbol without the quiet zone`() {
        val matrix = assertNotNull(QrCodeEncoder.encode("mobideck"))
        assertEquals(21, matrix.size)
        assertEquals(QrCodes.encode("mobideck").matrix, matrix)
        assertEquals(4, QrMatrix.QUIET_ZONE)
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `rows and matrix agree`() {
        val code = QrCodes.encode("hello")
        val fromRows = code.rows().joinToString("").map { it == '1' }.toBooleanArray()
        assertContentEquals(fromRows, BooleanArray(code.size * code.size) { code.matrix.dark(it % code.size, it / code.size) })
    }
}
