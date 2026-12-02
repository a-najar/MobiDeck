package dev.youdroid.mobideck.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `MobiDeck/protocol/fixtures` (embedded by `generateGoldenFixtures`), shared with the Node suite
 * `desktop-companion/src/protocol-fixtures.test.ts`. Both roles are checked: what the phone sends
 * the server must decode and re-encode unchanged, and the other way round.
 */
class GoldenFixturesTest {

    private fun fixtures(directory: String): Map<String, String> =
        GoldenFixtures.all.filterKeys { it.startsWith("$directory/") }.also { assertTrue(it.isNotEmpty(), "no fixtures in $directory") }

    @Test
    fun `every client fixture survives decode then encode`() {
        for ((name, text) in fixtures("client-to-server")) {
            val message = assertNotNull(RemoteProtocol.decodeClient(text), "$name: server could not decode it")
            assertSemanticallyEqual(text, RemoteProtocol.encode(message), name)
            assertNull(RemoteProtocol.decode(text), "$name: a client message must not decode as a server message")
        }
    }

    @Test
    fun `every server fixture survives decode then encode`() {
        for ((name, text) in fixtures("server-to-client")) {
            val message = assertNotNull(RemoteProtocol.decode(text), "$name: phone could not decode it")
            assertSemanticallyEqual(text, RemoteProtocol.encode(message), name)
            assertNull(RemoteProtocol.decodeClient(text), "$name: a server message must not decode as a client message")
        }
    }

    @Test
    fun `every message kind has a fixture`() {
        val clientTypes = fixtures("client-to-server").values.mapTo(HashSet()) { typeOf(it) }
        assertEquals(
            setOf("hello", "pair", "press", "selectProfile", "pointer", "scroll", "click", "typeText", "typeKey", "slide", "cameraStatus", "getImage"),
            clientTypes,
        )
        val serverTypes = fixtures("server-to-client").values.mapTo(HashSet()) { typeOf(it) }
        assertEquals(
            setOf(
                "welcome", "features", "keyState", "showPage", "profiles", "layout", "pressResult", "error", "strip",
                "sliderValue", "cameraDemand", "image",
            ),
            serverTypes,
        )
    }

    @Test
    fun `server builders produce the fixtures`() {
        val f = GoldenFixtures.all
        assertSemanticallyEqual(
            f.getValue("server-to-client/welcome-paired"),
            RemoteProtocol.encode(
                ServerMessages.welcome(
                    "0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d", "Ahmad's MacBook", "tok_0123456789abcdefABCDEF-_xyz", listOf("gestures", "profiles"),
                ),
            ),
            "welcome-paired",
        )
        assertSemanticallyEqual(
            f.getValue("server-to-client/key-state"),
            RemoteProtocol.encode(
                ServerMessages.keyState(
                    listOf(
                        WireKeyState("k-mute", on = true),
                        WireKeyState("k-mail", label = "Mail", caption = "3 new", badge = 3),
                        WireKeyState("k-cpu", value = 0.25, icon = "cpu"),
                        WireKeyState("k-logo"),
                    ),
                ),
            ),
            "key-state",
        )
        assertSemanticallyEqual(
            f.getValue("server-to-client/key-state-replace"),
            RemoteProtocol.encode(ServerMessages.keyState(listOf(WireKeyState("k-mute", on = false)), replace = true)),
            "key-state-replace",
        )
        assertSemanticallyEqual(
            f.getValue("server-to-client/profiles"),
            RemoteProtocol.encode(ServerMessages.profiles("default", listOf(WireProfileSummary("default", "Default"), WireProfileSummary("code", "Coding")))),
            "profiles",
        )
        assertSemanticallyEqual(
            f.getValue("server-to-client/strip-empty"),
            RemoteProtocol.encode(ServerMessages.strip(app = null, escape = null, items = emptyList(), controls = emptyList(), functionKeys = true)),
            "strip-empty",
        )
    }

    @Test
    fun `pairing links build and parse like the reference`() {
        for ((name, text) in fixtures("pairing-link")) {
            val root = Json.parseToJsonElement(text).jsonObject
            val link = root.getValue("link").jsonObject.let { l ->
                PairingUri(
                    hosts = l.getValue("hosts").jsonArray.map { it.jsonPrimitive.content },
                    port = l.getValue("port").jsonPrimitive.int,
                    serverId = l.getValue("serverId").jsonPrimitive.content,
                    serverName = l.getValue("serverName").jsonPrimitive.content,
                    code = l.getValue("code").jsonPrimitive.content,
                )
            }
            val uri = root.getValue("uri").jsonPrimitive.content
            assertEquals(uri, buildPairingUri(link), "$name: build")
            assertEquals(link, parsePairingUri(uri), "$name: parse")
        }
    }

    @Test
    fun `a press without gesture decodes as a tap - absent features as none`() {
        val press = RemoteProtocol.decodeClient("""{"type":"press","keyId":"k","requestId":"r"}""") as ClientMessage.Press
        assertNull(press.gesture)
        val hello = RemoteProtocol.decodeClient(
            """{"type":"hello","v":1,"deviceId":"d","deviceName":"n","token":"t","future":true}""",
        ) as ClientMessage.Hello
        assertEquals(emptyList(), hello.features)
    }

    @Test
    fun `garbage and unknown types decode to null in both roles`() {
        for (text in listOf("{", "null", "[]", "42", """{"type":3}""", """{"type":"runCommand","command":"rm -rf /"}""")) {
            assertNull(RemoteProtocol.decodeClient(text), text)
            assertNull(RemoteProtocol.decode(text), text)
        }
    }

    private fun typeOf(text: String): String = Json.parseToJsonElement(text).jsonObject.getValue("type").jsonPrimitive.content

    private fun assertSemanticallyEqual(expected: String, actual: String, name: String) {
        val want = normalise(Json.parseToJsonElement(expected))
        val got = normalise(Json.parseToJsonElement(actual))
        assertEquals(want, got, "$name\nexpected: $expected\nactual:   $actual")
    }

    /** Key order is irrelevant (JsonObject equality), numbers compare by value; `null` stays distinct from absent. */
    private fun normalise(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { normalise(it.value) })
        is JsonArray -> JsonArray(element.map(::normalise))
        JsonNull -> JsonNull
        is JsonPrimitive -> if (element.isString) element else element.doubleOrNull?.let(::JsonPrimitive) ?: element
    }
}
