package dev.youdroid.mobideck.protocol.relay

import dev.youdroid.mobideck.protocol.GoldenFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * `protocol/fixtures/relay-to-computer`, `relay-to-phone` and `mdx1`, shared with the Node suite
 * (`desktop-companion/src/protocol-fixtures.test.ts`, the reference): both roles decode and
 * re-encode them unchanged, the phone forwards offers into their relay-to-computer form, and MDX1
 * frames encode and decode byte for byte.
 */
class RelayFixturesTest {

    private fun fixtures(directory: String): Map<String, String> =
        GoldenFixtures.all.filterKeys { it.startsWith("$directory/") }.mapKeys { it.key.removePrefix("$directory/") }
            .also { assertTrue(it.isNotEmpty(), "no fixtures in $directory") }

    @Test
    fun `a computer decodes every relay-to-computer fixture and encodes it back`() {
        for ((name, text) in fixtures("relay-to-computer")) {
            val parsed = RelayCodec.decode(text, RelayRole.Computer)
            val message = assertIs<RelayParse.Ok>(parsed, "$name: $parsed").message
            assertSemanticallyEqual(text, RelayCodec.encode(message), name)
        }
    }

    @Test
    fun `the phone decodes every relay-to-phone fixture and encodes it back`() {
        for ((name, text) in fixtures("relay-to-phone")) {
            assertTrue(RelayWire.isRelayMessage(text), "$name: the phone routes it")
            val parsed = RelayCodec.decode(text, RelayRole.Phone)
            val message = assertIs<RelayParse.Ok>(parsed, "$name: $parsed").message
            assertSemanticallyEqual(text, RelayCodec.encode(message), name)
        }
    }

    @Test
    fun `a forwarded offer is the relay-to-computer fixture of the same name`() {
        val received = fixtures("relay-to-computer")
        val offers = fixtures("relay-to-phone").filterValues { typeOf(it) == RelayWire.OFFER }
        assertEquals(setOf("xfer-offer-files", "xfer-offer-clipboard"), offers.keys)
        for ((name, text) in offers) {
            val expected = received.getValue(name)
            val from = Json.parseToJsonElement(expected).jsonObject.getValue("from").jsonObject
            val fromId = from.getValue("id").jsonPrimitive.content
            val fromName = from.getValue("name").jsonPrimitive.content
            // The phone's raw forward (unknown keys kept) …
            assertSemanticallyEqual(expected, RelayWire.forwardedOffer(RelayWire.parse(text)!!, fromId, fromName), name)
            // … and the typed one.
            val out = assertIs<RelayMessage.XferOfferOut>((RelayCodec.decode(text, RelayRole.Phone) as RelayParse.Ok).message)
            assertSemanticallyEqual(expected, RelayCodec.encode(out.forwardedFrom(WirePeer(fromId, fromName))), name)
        }
    }

    @Test
    fun `every relay message kind has a fixture`() {
        assertEquals(RelayWire.MESSAGE_TYPES, fixtures("relay-to-computer").values.mapTo(HashSet(), ::typeOf))
        assertEquals(RelayWire.INBOUND_TYPES, fixtures("relay-to-phone").values.mapTo(HashSet(), ::typeOf))
    }

    @Test
    fun `the phones builders produce the fixtures`() {
        val f = fixtures("relay-to-computer")
        assertSemanticallyEqual(f.getValue("peers"), RelayWire.peers(listOf("b1d0c0de-0000-4000-8000-000000000001" to "Gaming PC")), "peers")
        assertSemanticallyEqual(f.getValue("peers-empty"), RelayWire.peers(emptyList()), "peers-empty")
        assertSemanticallyEqual(f.getValue("clip-request"), RelayWire.clipRequest("r-clip-1", "b1d0c0de-0000-4000-8000-000000000001"), "clip-request")
        assertSemanticallyEqual(f.getValue("xfer-cancel"), RelayWire.cancel("0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b", RelayWire.PEER_GONE), "xfer-cancel")
    }

    @Test
    fun `MDX1 frames encode and decode like the reference`() {
        for ((name, text) in fixtures("mdx1")) {
            val fixture = Json.parseToJsonElement(text).jsonObject
            val frame = hexToBytes(fixture.getValue("frame").jsonPrimitive.content)
            val decoded = Mdx1.decode(frame)
            val chunk = fixture["chunk"]?.jsonObject
            if (chunk != null) {
                val id = chunk.getValue("id").jsonPrimitive.content
                val index = chunk.getValue("index").jsonPrimitive.long
                val offset = chunk.getValue("offset").jsonPrimitive.long
                val payload = hexToBytes(chunk.getValue("payload").jsonPrimitive.content)
                assertEquals(fixture.getValue("frame").jsonPrimitive.content, bytesToHex(Mdx1.encode(id, index, offset, payload)), "$name: encode")
                assertEquals(Mdx1Decode.Ok(Mdx1Header(id, index, offset, payload.size)), decoded, name)
                assertEquals(bytesToHex(payload), bytesToHex(frame.copyOfRange(Mdx1.HEADER_BYTES, frame.size)), name)
            } else {
                val error = fixture.getValue("error").jsonObject
                val expected = Mdx1Decode.Invalid(error.getValue("reason").jsonPrimitive.content, error["id"]?.jsonPrimitive?.content)
                assertEquals(expected, decoded, name)
            }
        }
    }

    private fun typeOf(text: String): String = Json.parseToJsonElement(text).jsonObject.getValue("type").jsonPrimitive.content

    private fun assertSemanticallyEqual(expected: String, actual: String, name: String) {
        assertEquals(normalise(Json.parseToJsonElement(expected)), normalise(Json.parseToJsonElement(actual)), "$name\nexpected: $expected\nactual:   $actual")
    }

    /** Key order is irrelevant, numbers compare by value; `null` stays distinct from absent. */
    private fun normalise(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { normalise(it.value) })
        is JsonArray -> JsonArray(element.map(::normalise))
        JsonNull -> JsonNull
        is JsonPrimitive -> if (element.isString) element else element.doubleOrNull?.let(::JsonPrimitive) ?: element
    }
}

internal fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

internal fun bytesToHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        append("0123456789abcdef"[v shr 4])
        append("0123456789abcdef"[v and 0xF])
    }
}
