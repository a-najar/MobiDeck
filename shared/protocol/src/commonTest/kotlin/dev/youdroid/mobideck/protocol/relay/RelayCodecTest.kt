package dev.youdroid.mobideck.protocol.relay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports desktop-companion/src/relay/wire.test.ts (validators) and codec.test.ts (MDX1). */
class RelayCodecTest {
    private val id = "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b"
    private val server = "b1d0c0de-0000-4000-8000-000000000001"
    private val hash = "a".repeat(64)

    private fun ok(json: String, role: RelayRole = RelayRole.Computer): RelayMessage {
        val r = RelayCodec.decode(json, role)
        return assertIs<RelayParse.Ok>(r, "$json: $r").message
    }

    private fun bad(json: String, role: RelayRole = RelayRole.Computer): RelayParse.Invalid =
        assertIs<RelayParse.Invalid>(RelayCodec.decode(json, role), "$json should be rejected")

    private fun offer(extra: String = "", from: String = """"from":{"id":"$server","name":"MacBook"},""", files: String = """[{"path":"a.txt","size":3}]""") =
        """{"type":"xferOffer","id":"$id",$from"purpose":"files","files":$files,"total":3$extra}"""

    @Test
    fun `peers - list of id and name - de-duplicated - ids lowercased`() {
        assertEquals(RelayMessage.Peers(emptyList()), ok("""{"type":"peers","peers":[]}"""))
        assertEquals(
            RelayMessage.Peers(listOf(WirePeer(server, "PC"))),
            ok("""{"type":"peers","peers":[{"id":"${server.uppercase()}","name":"PC"},{"id":"$server","name":"again"}]}"""),
        )
        bad("""{"type":"peers"}""")
        bad("""{"type":"peers","peers":"x"}""")
        bad("""{"type":"peers","peers":[{"id":"nope","name":"PC"}]}""")
        bad("""{"type":"peers","peers":[{"id":"$server","name":""}]}""")
        bad("""{"type":"peers","peers":[{"id":"$server","name":"a\u0007b"}]}""")
        bad("""{"type":"peers","peers":[{"id":"$server","name":"${"x".repeat(129)}"}]}""")
        val nine = (0..RelayWire.MAX_PEERS).joinToString(",") { """{"id":"${server.dropLast(1)}${it % 10}","name":"P"}""" }
        bad("""{"type":"peers","peers":[$nine]}""")
    }

    @Test
    fun `clipRequest - requestId and a serverId`() {
        assertEquals(RelayMessage.ClipRequest("r1", server), ok("""{"type":"clipRequest","requestId":"r1","to":"$server"}"""))
        bad("""{"type":"clipRequest","to":"$server"}""")
        bad("""{"type":"clipRequest","requestId":"","to":"$server"}""")
        bad("""{"type":"clipRequest","requestId":"${"x".repeat(129)}","to":"$server"}""")
        bad("""{"type":"clipRequest","requestId":"r","to":"other"}""")
        bad("""{"type":"clipRequest","requestId":null,"to":"$server"}""")
    }

    @Test
    fun `xferOffer - shape only - limits and paths are the receivers job`() {
        assertEquals(
            RelayMessage.XferOfferIn(id, WirePeer(server, "MacBook"), XferPurpose.Files, listOf(XferFile("a.txt", 3)), 3),
            ok(offer()),
        )
        // Semantic problems still parse: the receiver answers them with xferCancel.
        ok(offer(files = """[{"path":"../evil","size":1}]""", extra = ""))
        ok(
            """{"type":"xferOffer","id":"$id","from":{"id":"$server","name":"M"},"purpose":"clipboard","clip":{"kind":"text"},""" +
                """"files":[{"path":"clipboard.txt","size":3}],"total":3,"requestId":"r"}""",
        )
        assertNull(bad(offer().replace(id, id.uppercase())).transferId, "uppercase ids are not transfer ids")
        for (variant in listOf(
            offer(from = """"from":{"id":"$server"},"""),
            offer(from = ""),
            offer().replace("\"purpose\":\"files\"", "\"purpose\":\"zip\""),
            offer(files = "[]"),
            offer(files = """[{"path":3,"size":1}]"""),
            offer(files = """[{"path":"a","size":-1}]"""),
            offer(files = """[{"path":"a","size":1.5}]"""),
            offer().replace("\"total\":3", "\"total\":\"3\""),
            offer().replace("\"purpose\":\"files\"", "\"purpose\":\"clipboard\""), // without clip
            offer(extra = ""","clip":{"kind":"video"}"""),
            offer(extra = ""","requestId":7"""),
        )) {
            assertEquals(id, bad(variant).transferId, variant)
        }
    }

    @Test
    fun `numbers follow JavaScript - integral doubles count - unsafe integers do not`() {
        assertEquals(RelayMessage.XferProgress(id, 1000), ok("""{"type":"xferProgress","id":"$id","received":1e3}"""))
        assertEquals(RelayMessage.XferProgress(id, 5), ok("""{"type":"xferProgress","id":"$id","received":5.0}"""))
        bad("""{"type":"xferProgress","id":"$id","received":-1}""")
        bad("""{"type":"xferProgress","id":"$id","received":9007199254740993}""")
        bad("""{"type":"xferProgress","id":"$id","received":true}""")
        bad("""{"type":"xferProgress","id":"$id","received":null}""")
    }

    @Test
    fun `xferAccept - xferProgress - xferEnd`() {
        assertEquals(RelayMessage.XferAccept(id, listOf(ResumeOffset(0, 10))), ok("""{"type":"xferAccept","id":"$id","resume":[{"index":0,"offset":10}]}"""))
        bad("""{"type":"xferAccept","id":"$id"}""")
        bad("""{"type":"xferAccept","id":"$id","resume":[{"index":-1,"offset":0}]}""")
        bad("""{"type":"xferAccept","id":"$id","resume":[{"index":0,"offset":"x"}]}""")
        bad("""{"type":"xferAccept","id":"$id","resume":[{"index":1001,"offset":0}]}""")
        assertEquals(RelayMessage.XferProgress(id, 0), ok("""{"type":"xferProgress","id":"$id","received":0}"""))
        assertEquals(RelayMessage.XferEnd(id, listOf(hash)), ok("""{"type":"xferEnd","id":"$id","sha256":["$hash"]}"""))
        bad("""{"type":"xferEnd","id":"$id","sha256":["${"A".repeat(64)}"]}""")
        bad("""{"type":"xferEnd","id":"$id","sha256":"x"}""")
    }

    @Test
    fun `xferDone and xferCancel`() {
        assertEquals(RelayMessage.XferDone.Saved(id, "a.txt"), ok("""{"type":"xferDone","id":"$id","ok":true,"saved":"a.txt"}"""))
        assertEquals(RelayMessage.XferDone.Failed(id, "HASH_MISMATCH"), ok("""{"type":"xferDone","id":"$id","ok":false,"reason":"HASH_MISMATCH"}"""))
        bad("""{"type":"xferDone","id":"$id","ok":true}""")
        bad("""{"type":"xferDone","id":"$id","ok":false,"reason":"lower"}""")
        bad("""{"type":"xferDone","id":"$id","ok":"yes"}""")
        assertEquals(RelayMessage.XferCancel(id, "CANCELLED"), ok("""{"type":"xferCancel","id":"$id","reason":"CANCELLED"}"""))
        assertEquals(
            RelayMessage.XferCancel(id, "EMPTY_CLIPBOARD", "r"),
            ok("""{"type":"xferCancel","id":"$id","reason":"EMPTY_CLIPBOARD","requestId":"r"}"""),
        )
        // Unknown codes from a newer peer still parse (shown as a generic error).
        ok("""{"type":"xferCancel","id":"$id","reason":"FUTURE_CODE"}""")
        bad("""{"type":"xferCancel","id":"$id"}""")
        bad("""{"type":"xferCancel","id":"nope","reason":"ERROR"}""")
    }

    @Test
    fun `the phone role reads offers with to and refuses phone-only messages`() {
        val out = ok("""{"type":"xferOffer","id":"$id","to":"${server.uppercase()}","purpose":"files","files":[{"path":"a","size":1}],"total":1}""", RelayRole.Phone)
        assertEquals(RelayMessage.XferOfferOut(id, server, XferPurpose.Files, listOf(XferFile("a", 1)), 1), out)
        assertEquals(id, bad(offer(), RelayRole.Phone).transferId, "a computer never sends from")
        bad("""{"type":"peers","peers":[]}""", RelayRole.Phone)
        bad("""{"type":"clipRequest","requestId":"r","to":"$server"}""", RelayRole.Phone)
    }

    @Test
    fun `garbage - oversized and non-relay text is invalid`() {
        for (text in listOf("{", "[]", "null", """{"type":"press"}""", """{"type":3}""", "\"" + "x".repeat(RelayWire.MAX_TEXT_CHARS) + "\"")) {
            bad(text)
        }
        assertFalse(RelayWire.isRelayMessage("""{"type":"peers","peers":[]}"""), "peers never travel computer → phone")
        assertTrue(RelayWire.isRelayMessage("""{"type":"xferProgress","id":"$id","received":1}"""))
    }

    @Test
    fun `reason codes`() {
        assertEquals("NO_SPACE", RelayWire.knownReason("NO_SPACE"))
        assertEquals("ERROR", RelayWire.knownReason("WHATEVER"))
        assertEquals(11, RelayWire.REASONS.size)
    }

    // ---- MDX1 (codec.test.ts) ----

    @Test
    fun `MDX1 round-trips id - index - offset and payload`() {
        val cases = listOf(Triple(0L, 0L, 1), Triple(7L, 123_456_789L, 1000), Triple(999L, (1L shl 31) + 5, Mdx1.MAX_PAYLOAD_BYTES), Triple(0xFFFF_FFFFL, RelayCodec.MAX_SAFE_INTEGER - 10, 3))
        for ((index, offset, size) in cases) {
            val payload = ByteArray(size) { (index % 256).toByte() }
            val frame = Mdx1.encode(id, index, offset, payload)
            assertEquals(32 + size, frame.size)
            assertTrue(Mdx1.isRelayFrame(frame))
            assertEquals(Mdx1Decode.Ok(Mdx1Header(id, index, offset, size)), Mdx1.decode(frame))
            assertTrue(payload.contentEquals(frame.copyOfRange(32, frame.size)))
        }
    }

    @Test
    fun `MDX1 lays out the header exactly as the spec says`() {
        val frame = Mdx1.encode(id, 2, 0x0102030405, byteArrayOf(0xAA.toByte()))
        assertEquals("4d445831" + "0f8e4a2c1b3d4e5f8a9b0c1d2e3f4a5b" + "00000002" + "0000000102030405" + "aa", bytesToHex(frame))
        // A slice of a bigger buffer, as a sender reads files.
        val slice = Mdx1.encode(id, 2, 0x0102030405, byteArrayOf(1, 0xAA.toByte(), 2), from = 1, length = 1)
        assertTrue(frame.contentEquals(slice))
    }

    @Test
    fun `MDX1 refuses frames that are not MDX1 - too short - empty - oversized or with a huge offset`() {
        assertFalse(Mdx1.isRelayFrame(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0, 0)))
        assertEquals(Mdx1Decode.Invalid(Mdx1.NOT_MDX1), Mdx1.decode(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2)))
        assertEquals(Mdx1Decode.Invalid(Mdx1.SHORTER_THAN_HEADER), Mdx1.decode("MDX1short".encodeToByteArray()))
        val header = Mdx1.encode(id, 0, 0, byteArrayOf(1)).copyOfRange(0, 32)
        assertEquals(Mdx1Decode.Invalid(Mdx1.NO_PAYLOAD, id), Mdx1.decode(header), "the id is reported so the transfer can be cancelled")
        assertEquals(Mdx1Decode.Invalid(Mdx1.PAYLOAD_TOO_LARGE, id), Mdx1.decode(header + ByteArray(Mdx1.MAX_PAYLOAD_BYTES + 1)))
        val huge = Mdx1.encode(id, 0, 0, byteArrayOf(1)).also { it[24] = 0x10 } // 2^60
        assertEquals(Mdx1Decode.Invalid(Mdx1.OFFSET_OUT_OF_RANGE, id), Mdx1.decode(huge))
        assertFailsWith<IllegalArgumentException> { Mdx1.encode(id, 0, 0, ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { Mdx1.encode(id, 0, 0, ByteArray(Mdx1.MAX_PAYLOAD_BYTES + 1)) }
        assertFailsWith<IllegalArgumentException> { Mdx1.encode(id, -1, 0, ByteArray(1)) }
        assertFailsWith<IllegalArgumentException> { Mdx1.encode(id.uppercase(), 0, 0, ByteArray(1)) }
    }
}
