package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.protocol.ProfileDto
import dev.youdroid.mobideck.protocol.PageDto
import dev.youdroid.mobideck.protocol.KeyDto
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RemoteProtocolTest {

    @Test
    fun `client messages carry the type discriminator from PROTOCOL md`() {
        val pair = Json.parseToJsonElement(RemoteProtocol.encode(ClientMessage.Pair(1, "dev", "Pixel", "123456"))).jsonObject
        assertEquals("pair", pair["type"]?.jsonPrimitive?.content)
        assertEquals("123456", pair["code"]?.jsonPrimitive?.content)

        val press = Json.parseToJsonElement(RemoteProtocol.encode(ClientMessage.Press("k1", "r-1"))).jsonObject
        assertEquals("press", press["type"]?.jsonPrimitive?.content)
        assertEquals("k1", press["keyId"]?.jsonPrimitive?.content)
    }

    @Test
    fun `welcome without a token decodes with token null`() {
        val message = RemoteProtocol.decode("""{"type":"welcome","v":1,"serverId":"s","serverName":"Mac"}""")
        assertEquals(ServerMessage.Welcome(1, "s", "Mac", null), message)
    }

    @Test
    fun `unknown fields are ignored - unknown types and garbage decode to null`() {
        val withExtra = RemoteProtocol.decode("""{"type":"error","code":"BAD_CODE","message":"x","future":true}""")
        assertEquals(ServerMessage.Error("BAD_CODE", "x"), withExtra)
        assertNull(RemoteProtocol.decode("""{"type":"somethingNew"}"""))
        assertNull(RemoteProtocol.decode("not json"))
        assertNull(RemoteProtocol.decode("""{"type":"layout"}"""))
    }

    @Test
    fun `layout maps to the domain and drops keys outside the grid`() {
        val text = """
            {"type":"layout","profile":{"name":"P","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"a","slot":0,"label":"A","glyph":"⏯","background":"#C9303A"},
              {"id":"b","slot":1,"label":"B","background":"red"},
              {"id":"c","slot":2,"label":"off grid"},
              {"id":"d","slot":0,"label":"duplicate slot"}
            ]}]}}
        """.trimIndent()
        val profile = (RemoteProtocol.decode(text) as ServerMessage.Layout).profile.toDomain()
        val keys = profile.pages.single().keys
        assertEquals(listOf("a", "b"), keys.map { it.id })
        assertEquals(0xC9303A, keys[0].backgroundRgb)
        assertNull(keys[1].backgroundRgb, "invalid colour falls back to the theme")
        assertEquals("⏯", keys[0].glyph)
    }

    @Test
    fun `grid dimensions are clamped and long text is truncated without splitting emoji`() {
        val dto = ProfileDto(
            name = "P", columns = 99, rows = 0,
            pages = listOf(PageDto("p", "P", listOf(KeyDto("k", 0, label = "x".repeat(40), glyph = "😀😀😀😀😀")))),
        )
        val profile = dto.toDomain()
        assertEquals(8, profile.columns)
        assertEquals(1, profile.rows)
        val key = profile.pages.single().keys.single()
        assertEquals(24, key.label.length)
        assertEquals("😀😀😀😀", key.glyph)
    }

    @Test
    fun `close codes map to protocol errors`() {
        assertEquals("PAIRING_REQUIRED", RemoteProtocol.errorCodeForClose(4003))
        assertEquals("BAD_CODE", RemoteProtocol.errorCodeForClose(4004))
        assertTrue(RemoteProtocol.errorCodeForClose(1000) == null)
    }

    @Test
    fun `image messages are accepted only when the bytes match the hash`() {
        val png = "fake png bytes".encodeToByteArray()
        val data = kotlin.io.encoding.Base64.encode(png)
        val good = ServerMessage.Image(sha256Hex(png), "image/png", data)
        assertContentEquals(png, good.verifiedImageBytes())

        assertNull(good.copy(hash = sha256Hex("other".encodeToByteArray())).verifiedImageBytes())
        assertNull(good.copy(mime = "image/svg+xml").verifiedImageBytes())
        assertNull(good.copy(data = "%%% not base64").verifiedImageBytes())
        assertNull(good.copy(hash = "../../etc/passwd").verifiedImageBytes())
    }

    @Test
    fun `oversized images are rejected even with a matching hash`() {
        val big = ByteArray(MAX_IMAGE_BYTES + 1)
        val message = ServerMessage.Image(sha256Hex(big), "image/png", kotlin.io.encoding.Base64.encode(big))
        assertNull(message.verifiedImageBytes())
    }

    @Test
    fun `layout image hashes are kept only when well formed`() {
        val hash = "a".repeat(64)
        val layout = RemoteProtocol.decode(
            """{"type":"layout","profile":{"name":"P","columns":2,"rows":1,"pages":[{"id":"m","name":"M","keys":[""" +
                """{"id":"a","slot":0,"label":"A","image":"$hash"},{"id":"b","slot":1,"label":"B","image":"NOT-A-HASH"}]}]}}""",
        ) as ServerMessage.Layout
        val keys = layout.profile.toDomain().pages.single().keys
        assertEquals(listOf(hash, null), keys.map { it.imageHash })
    }

    @Test
    fun `getImage encodes per the spec`() {
        assertEquals("""{"type":"getImage","hash":"abc"}""", RemoteProtocol.encode(ClientMessage.GetImage("abc")))
    }

    @Test
    fun `v1_3 icon names map to the domain when well formed - known or not`() {
        val layout = RemoteProtocol.decode(
            """{"type":"layout","profile":{"name":"P","columns":4,"rows":1,"pages":[{"id":"m","name":"M","keys":[""" +
                """{"id":"a","slot":0,"label":"Play","icon":"play-pause","glyph":"⏯"},""" +
                """{"id":"b","slot":1,"label":"Future","icon":"hologram-2"},""" +
                """{"id":"c","slot":2,"label":"Bad","icon":"Play Pause"},""" +
                """{"id":"d","slot":3,"label":"None"}]}]}}""",
        ) as ServerMessage.Layout
        val keys = layout.profile.toDomain().pages.single().keys
        assertEquals(listOf("play-pause", "hologram-2", null, null), keys.map { it.iconName })
        assertEquals("⏯", keys[0].glyph, "the glyph stays as the fallback")
    }

    @Test
    fun `icon names are bounded to the v1_3 charset and length`() {
        assertEquals("a".repeat(32), "a".repeat(32).validIconName())
        assertNull("a".repeat(33).validIconName())
        assertNull("".validIconName())
        assertNull("../etc".validIconName())
        assertNull(null.validIconName())
    }
}
