package dev.youdroid.mobideck.desktop.server.session

import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.RemoteProtocol
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** Ports protocol.test.ts and protocol-v14.test.ts (parseClientMessage), plus the golden fixtures. */
class ClientMessageValidatorTest {
    private val deviceId = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"

    private fun obj(vararg fields: Pair<String, Any?>): String = buildJsonObject {
        for ((k, v) in fields) {
            when (v) {
                null -> Unit // left out, as JSON.stringify does with undefined
                is String -> put(k, v)
                is Number -> put(k, v)
                is Boolean -> put(k, v)
                is JsonElement -> put(k, v)
                is List<*> -> put(k, JsonArray(v.map { item -> if (item is Number) JsonPrimitive(item) else JsonPrimitive(item as String) }))
                else -> error("unsupported $v")
            }
        }
    }.toString()

    private fun ok(raw: String): ClientMessage = assertIs<ParseResult.Ok>(parseClientMessage(raw), raw).message

    private fun expectBad(raw: String, type: String?) {
        val result = assertIs<ParseResult.Bad>(parseClientMessage(raw), raw)
        assertEquals("BAD_MESSAGE" to type, result.code to result.type, raw)
    }

    @Test
    fun `rejects malformed JSON and non-objects`() {
        for (raw in listOf("{", "null", "[]", "42", "\"hello\"")) expectBad(raw, null)
    }

    @Test
    fun `rejects a missing or non-string type, reports unknown types with the type`() {
        expectBad("{}", null)
        expectBad("""{"type":3}""", null)
        expectBad(obj("type" to "runCommand", "command" to "rm -rf /"), "runCommand")
    }

    private val hello = arrayOf("type" to "hello", "v" to 1, "deviceId" to deviceId, "deviceName" to "Pixel 9", "token" to "abc_DEF-123")

    @Test
    fun `accepts a valid hello, ignores unknown fields, features default to empty`() {
        assertEquals(ClientMessage.Hello(1, deviceId, "Pixel 9", "abc_DEF-123", emptyList()), ok(obj(*hello, "future" to true)))
    }

    @Test
    fun `UNSUPPORTED_VERSION for v != 1, before checking other fields`() {
        val result = assertIs<ParseResult.Bad>(parseClientMessage(obj("type" to "hello", "v" to 2)))
        assertEquals("UNSUPPORTED_VERSION", result.code)
        assertEquals("Protocol version 2 is not supported (server speaks 1)", result.reason)
        val pair = assertIs<ParseResult.Bad>(parseClientMessage(obj("type" to "pair", "v" to 0, "deviceId" to deviceId, "deviceName" to "P", "code" to "123456")))
        assertEquals("UNSUPPORTED_VERSION", pair.code)
    }

    @Test
    fun `rejects missing v, bad deviceId, long deviceName and bad token`() {
        fun with(key: String, value: Any?) = obj(*hello.filter { it.first != key }.toTypedArray(), key to value)
        for (raw in listOf(
            with("v", null), with("v", "1"), with("deviceId", "not-a-uuid"), with("deviceName", "x".repeat(65)),
            with("deviceName", 5), with("token", "has spaces"), with("token", null),
        )) {
            expectBad(raw, "hello")
        }
        assertIs<ParseResult.Ok>(parseClientMessage(with("deviceName", "x".repeat(64))))
        assertIs<ParseResult.Ok>(parseClientMessage(with("deviceName", "")))
    }

    @Test
    fun `pair accepts a wrong-format code (it must count as an attempt) but not a non-string one`() {
        val pair = arrayOf("type" to "pair", "v" to 1, "deviceId" to deviceId, "deviceName" to "Pixel 9")
        assertEquals(ClientMessage.Pair(1, deviceId, "Pixel 9", "123456", emptyList()), ok(obj(*pair, "code" to "123456")))
        assertIs<ParseResult.Ok>(parseClientMessage(obj(*pair, "code" to "12")))
        expectBad(obj(*pair, "code" to 123456), "pair")
    }

    @Test
    fun `features keep well-formed names, de-duplicate, drop garbled entries`() {
        val raw = """{"type":"hello","v":1,"deviceId":"$deviceId","deviceName":"Pixel","token":"tok","features":["keyState","keyState","folders","bad name",3,"${"x".repeat(33)}"]}"""
        assertEquals(listOf("keyState", "folders"), assertIs<ClientMessage.Hello>(ok(raw)).features)
        expectBad(obj(*hello, "features" to "keyState"), "hello")
        expectBad(obj(*hello, "features" to (0 until 33).map { "f" + "a".repeat(it % 5) }), "hello")
        expectBad(obj("type" to "pair", "v" to 1, "deviceId" to deviceId, "deviceName" to "P", "code" to "123456", "features" to JsonObject(emptyMap())), "pair")
        assertEquals(emptyList(), parseFeatureList(null))
        assertNull(parseFeatureList(JsonNull))
    }

    @Test
    fun `press - gesture defaults to tap, rejects bad fields with type press`() {
        assertEquals(ClientMessage.Press("obs-record", "r-42", "tap"), ok(obj("type" to "press", "keyId" to "obs-record", "requestId" to "r-42")))
        for (gesture in listOf("tap", "hold", "double")) {
            assertEquals(gesture, assertIs<ClientMessage.Press>(ok(obj("type" to "press", "keyId" to "k", "requestId" to "r", "gesture" to gesture))).gesture)
        }
        expectBad(obj("type" to "press", "keyId" to "k", "requestId" to "r", "gesture" to "triple"), "press")
        expectBad(obj("type" to "press", "keyId" to "k", "requestId" to "r", "gesture" to 1), "press")
        for (raw in listOf(obj("type" to "press", "requestId" to "r"), obj("type" to "press", "keyId" to "k"), obj("type" to "press", "keyId" to "", "requestId" to "r"))) {
            expectBad(raw, "press")
        }
        expectBad(obj("type" to "press", "keyId" to "k", "requestId" to "x".repeat(129)), "press")
    }

    @Test
    fun `an explicit null in a field the reference defaults with ?? means the default`() {
        assertEquals(ClientMessage.Press("k", "r", "tap"), ok("""{"type":"press","keyId":"k","requestId":"r","gesture":null}"""))
        assertEquals(ClientMessage.Click("left", "click"), ok("""{"type":"click","button":"left","state":null}"""))
        assertEquals(ClientMessage.TypeKey("a", emptyList()), ok("""{"type":"typeKey","key":"a","modifiers":null}"""))
        // Required fields stay required: null is not a value there (as in the reference).
        expectBad("""{"type":"press","keyId":null,"requestId":"r"}""", "press")
        expectBad("""{"type":"click","button":null}""", "click")
    }

    @Test
    fun `getImage needs 64 lowercase hex chars`() {
        val hash = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        assertEquals(ClientMessage.GetImage(hash), ok(obj("type" to "getImage", "hash" to hash, "extra" to 1)))
        for (bad in listOf(null, hash.uppercase(), hash.drop(1), 42, "${hash}0")) expectBad(obj("type" to "getImage", "hash" to bad), "getImage")
    }

    @Test
    fun `slide clamps the value to 0-1`() {
        assertEquals(ClientMessage.Slide("vol", 1f), ok(obj("type" to "slide", "id" to "vol", "value" to 3)))
        assertEquals(ClientMessage.Slide("vol", 0f), ok(obj("type" to "slide", "id" to "vol", "value" to -1)))
        expectBad(obj("type" to "slide", "id" to "vol", "value" to "1"), "slide")
        expectBad(obj("type" to "slide", "value" to 0.5), "slide")
    }

    @Test
    fun `selectProfile ids`() {
        assertEquals(ClientMessage.SelectProfile("code-2"), ok(obj("type" to "selectProfile", "id" to "code-2")))
        for (id in listOf(null, "", "has space", "x".repeat(65), 7)) expectBad(obj("type" to "selectProfile", "id" to id), "selectProfile")
    }

    @Test
    fun `pointer and scroll clamp to plus-minus 1000`() {
        assertEquals(ClientMessage.Pointer(1.5f, -3f), ok(obj("type" to "pointer", "dx" to 1.5, "dy" to -3)))
        assertEquals(ClientMessage.Scroll(1000f, -1000f), ok(obj("type" to "scroll", "dx" to 5000, "dy" to -5000)))
        expectBad(obj("type" to "pointer", "dx" to 1), "pointer")
        expectBad(obj("type" to "scroll", "dx" to "1", "dy" to 2), "scroll")
        expectBad("""{"type":"pointer","dx":null,"dy":0}""", "pointer")
    }

    @Test
    fun `click defaults state to click`() {
        assertEquals(ClientMessage.Click("right", "click"), ok(obj("type" to "click", "button" to "right")))
        assertEquals(ClientMessage.Click("left", "down"), ok(obj("type" to "click", "button" to "left", "state" to "down")))
        expectBad(obj("type" to "click", "button" to "back"), "click")
        expectBad(obj("type" to "click", "button" to "left", "state" to "hold"), "click")
    }

    @Test
    fun `typeText allows newline and tab only`() {
        assertEquals(ClientMessage.TypeText("hi\tthere\n"), ok(obj("type" to "typeText", "text" to "hi\tthere\n")))
        assertIs<ParseResult.Ok>(parseClientMessage(obj("type" to "typeText", "text" to "x".repeat(256))))
        for (text in listOf("", "x".repeat(257), "a\u0000b", "esc\u001b[31m", "\r", "\u007f", 5)) expectBad(obj("type" to "typeText", "text" to text), "typeText")
    }

    @Test
    fun `typeKey takes one key name and unique modifiers`() {
        assertEquals(ClientMessage.TypeKey("enter", emptyList()), ok(obj("type" to "typeKey", "key" to "enter")))
        assertEquals(ClientMessage.TypeKey("a", listOf("cmd", "shift")), ok(obj("type" to "typeKey", "key" to "a", "modifiers" to listOf("cmd", "shift"))))
        expectBad(obj("type" to "typeKey", "key" to "hyper"), "typeKey")
        expectBad(obj("type" to "typeKey", "key" to "cmd"), "typeKey")
        expectBad(obj("type" to "typeKey", "key" to "A"), "typeKey")
        expectBad(obj("type" to "typeKey", "key" to "a", "modifiers" to listOf("cmd", "cmd")), "typeKey")
        expectBad(obj("type" to "typeKey", "key" to "a", "modifiers" to listOf("meta")), "typeKey")
        expectBad(obj("type" to "typeKey", "key" to "a", "modifiers" to "cmd"), "typeKey")
    }

    @Test
    fun `cameraStatus needs a boolean and a facing`() {
        assertEquals(ClientMessage.CameraStatus(true, "back"), ok(obj("type" to "cameraStatus", "streaming" to true, "facing" to "back")))
        expectBad(obj("type" to "cameraStatus", "streaming" to "yes", "facing" to "back"), "cameraStatus")
        expectBad(obj("type" to "cameraStatus", "streaming" to true, "facing" to "side"), "cameraStatus")
    }

    @Test
    fun `relay messages are recognised by type`() {
        assertEquals(ParseResult.Relay("peers", Json.parseToJsonElement("""{"type":"peers","x":1}""") as JsonObject), parseClientMessage("""{"type":"peers","x":1}"""))
    }

    @Test
    fun `message tables - every authenticated type needs auth, features as in the reference`() {
        for (type in listOf("selectProfile", "pointer", "scroll", "click", "typeText", "typeKey")) assertTrue(type in AUTHENTICATED_TYPES, type)
        assertTrue("hello" !in AUTHENTICATED_TYPES)
        assertEquals(
            mapOf(
                "selectProfile" to "profiles", "pointer" to "pointer", "scroll" to "pointer", "click" to "pointer", "typeText" to "keyboard", "typeKey" to "keyboard",
                "cameraStatus" to "camera", "peers" to "relay", "clipRequest" to "relay", "xferOffer" to "relay", "xferAccept" to "relay",
                "xferProgress" to "relay", "xferEnd" to "relay", "xferDone" to "relay", "xferCancel" to "relay",
            ),
            FEATURE_FOR_MESSAGE,
        )
    }

    @Test
    fun `clampResultMessage caps at 200 chars`() {
        assertEquals("short", clampResultMessage("short"))
        assertEquals(200, clampResultMessage("x".repeat(500)).length)
        assertTrue(clampResultMessage("x".repeat(500)).endsWith("…"))
    }

    /** Like protocol-fixtures.test.ts: every golden client message validates to itself. */
    @Test
    fun `every golden client-to-server fixture validates and re-encodes unchanged`() {
        val dir: Path = Paths.get(System.getProperty("mobideck.fixtures") ?: "../../protocol/fixtures").resolve("client-to-server")
        val files = dir.listDirectoryEntries().filter { it.extension == "json" }
        assertTrue(files.size >= 14, "fixtures found in $dir: ${files.size}")
        for (file in files) {
            val text = Files.readString(file)
            val message = assertIs<ParseResult.Ok>(parseClientMessage(text), file.name).message
            assertSemanticallyEqual(Json.parseToJsonElement(text), Json.parseToJsonElement(RemoteProtocol.encode(message)), file.name)
        }
    }

    private fun assertSemanticallyEqual(expected: JsonElement, actual: JsonElement, name: String) {
        fun norm(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { norm(it.value) })
            is JsonArray -> JsonArray(e.map(::norm))
            is JsonPrimitive -> if (!e.isString && e.doubleOrNull != null) JsonPrimitive(e.doubleOrNull) else e
        }
        assertEquals(norm(expected), norm(actual), name)
    }
}
