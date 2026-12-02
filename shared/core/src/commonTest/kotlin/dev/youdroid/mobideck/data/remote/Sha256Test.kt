package dev.youdroid.mobideck.data.remote

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Key images are content-addressed by SHA-256 (PROTOCOL.md `image`), so every platform must hash
 * bit-identically. FIPS 180-2 vectors plus the padding boundaries (55/56/64 bytes).
 */
class Sha256Test {

    @Test
    fun `matches the FIPS 180-2 vectors`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc".encodeToByteArray()))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            sha256Hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()),
        )
    }

    @Test
    fun `hashes one million bytes`() {
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            sha256Hex(ByteArray(1_000_000) { 'a'.code.toByte() }),
        )
    }

    @Test
    fun `handles every padding boundary`() {
        val expected = mapOf(
            55 to "9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318",
            56 to "b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a",
            64 to "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb",
        )
        for ((length, hash) in expected) {
            assertEquals(hash, sha256Hex(ByteArray(length) { 'a'.code.toByte() }), "length $length")
        }
    }

    @Test
    fun `treats bytes as unsigned and prints lower-case hex`() {
        assertEquals(
            "f742b965f156c10374bc23aea96e3a8aff8facd6fc079defeaa30219ad86f211",
            sha256Hex(byteArrayOf(0x00, 0xff.toByte(), 0x80.toByte())),
        )
    }
}
