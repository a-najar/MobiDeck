package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.protocol.KeyDto
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.protocol.ServerMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Ports config.test.ts (the parts phase 1 owns; action content rules are tested with actions/validate). */
class ProfileConfigTest {
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private val base = """
        {"name":"Test","columns":3,"rows":2,"pages":[{"id":"main","name":"Main","keys":[
          {"id":"k1","slot":0,"label":"One","glyph":"⏺","background":"#C9303A","foreground":"#ffffff","action":{"type":"text","text":"hi"}},
          {"id":"k2","slot":5,"label":"","action":{"type":"openUrl","url":"https://example.com"}}
        ]}]}
    """.trimIndent()

    /** Edits the base profile as a mutable JSON tree. */
    private fun mutate(edit: (MutableMap<String, Any?>) -> Unit): JsonElement {
        @Suppress("UNCHECKED_CAST")
        val tree = toMutable(json(base)) as MutableMap<String, Any?>
        edit(tree)
        return fromMutable(tree)
    }

    private fun toMutable(e: JsonElement): Any? = when (e) {
        is JsonObject -> e.mapValuesTo(LinkedHashMap()) { toMutable(it.value) }
        is JsonArray -> e.mapTo(mutableListOf()) { toMutable(it) }
        is JsonPrimitive -> e
    }

    private fun fromMutable(v: Any?): JsonElement = when (v) {
        is Map<*, *> -> JsonObject(v.entries.associate { (k, value) -> k as String to fromMutable(value) })
        is List<*> -> JsonArray(v.map(::fromMutable))
        is JsonElement -> v
        is String -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        null -> JsonNull
        else -> error("unsupported $v")
    }

    @Suppress("UNCHECKED_CAST")
    private fun MutableMap<String, Any?>.page(i: Int) = (this["pages"] as MutableList<Any?>)[i] as MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun MutableMap<String, Any?>.key(page: Int, i: Int) = (page(page)["keys"] as MutableList<Any?>)[i] as MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun MutableMap<String, Any?>.pages() = this["pages"] as MutableList<Any?>

    private fun errorsFor(profile: JsonElement): List<String> = when (val r = validateProfileConfig(profile)) {
        is ConfigResult.Ok -> emptyList()
        is ConfigResult.Invalid -> r.errors.map { "${it.path}: ${it.message}" }
    }

    private fun expectError(fragment: String, edit: (MutableMap<String, Any?>) -> Unit) {
        val errors = errorsFor(mutate(edit))
        assertTrue(errors.any { it.contains(fragment) }, "expected an error at $fragment, got $errors")
    }

    private fun ok(profile: JsonElement): ProfileConfig = assertIs<ConfigResult.Ok>(validateProfileConfig(profile)).config

    private fun leaf() = json("""{"type":"text","text":"x"}""")

    @Test
    fun `accepts a valid profile and the bundled example`() {
        assertEquals(emptyList(), errorsFor(json(base)))
        val example = parseConfigText(DesktopCompanion.bundledExampleProfile())
        assertEquals(emptyList(), (example as? ConfigResult.Invalid)?.errors.orEmpty())
    }

    @Test
    fun `checks grid bounds`() {
        expectError("columns") { it["columns"] = 0 }
        expectError("columns") { it["columns"] = 9 }
        expectError("rows") { it["rows"] = 7 }
        expectError("rows") { it["rows"] = 1.5 }
        assertEquals(emptyList(), errorsFor(mutate { it["rows"] = 2.0 }), "2.0 is an integer, as Number.isInteger says")
    }

    @Test
    fun `checks the profile name`() {
        expectError("name") { it["name"] = "" }
        expectError("name") { it["name"] = "x".repeat(65) }
    }

    @Test
    fun `checks the page count 1 to 20`() {
        expectError("pages") { it["pages"] = mutableListOf<Any?>() }
        expectError("pages") { it["pages"] = (0 until 21).map { i -> mapOf("id" to "p$i", "name" to "P", "keys" to emptyList<Any>()) } }
    }

    @Test
    fun `rejects duplicate page ids and bad page names`() {
        expectError("pages[1].id") { it.pages() += mapOf("id" to "main", "name" to "Again", "keys" to emptyList<Any>()) }
        expectError("pages[0].name") { it.page(0)["name"] = "" }
    }

    @Test
    fun `rejects more keys than slots`() {
        expectError("pages[0].keys") { p ->
            p.page(0)["keys"] = (0 until 7).map { i -> mapOf("id" to "k$i", "slot" to i % 6, "label" to "", "action" to leaf()) }
        }
    }

    @Test
    fun `rejects key ids that are malformed or duplicated across pages`() {
        expectError("keys[0].id") { it.key(0, 0)["id"] = "has space" }
        expectError("keys[0].id") { it.key(0, 0)["id"] = "x".repeat(65) }
        expectError("pages[1].keys[0].id") { it.pages() += mapOf("id" to "two", "name" to "Two", "keys" to listOf(mapOf("id" to "k1", "slot" to 0, "label" to "", "action" to leaf()))) }
    }

    @Test
    fun `rejects out-of-range and duplicated slots, allows the same slot on other pages`() {
        expectError("keys[0].slot") { it.key(0, 0)["slot"] = 6 }
        expectError("keys[0].slot") { it.key(0, 0)["slot"] = -1 }
        expectError("keys[1].slot") { it.key(0, 1)["slot"] = 0 }
        assertEquals(emptyList(), errorsFor(mutate { it.pages() += mapOf("id" to "two", "name" to "Two", "keys" to listOf(mapOf("id" to "other", "slot" to 0, "label" to "", "action" to leaf()))) }))
    }

    @Test
    fun `checks label, glyph and colours`() {
        expectError("label") { it.key(0, 0)["label"] = "x".repeat(25) }
        expectError("label") { it.key(0, 0).remove("label") }
        expectError("glyph") { it.key(0, 0)["glyph"] = "abcde" }
        expectError("glyph") { it.key(0, 0)["glyph"] = "" }
        expectError("background") { it.key(0, 0)["background"] = "red" }
        expectError("foreground") { it.key(0, 0)["foreground"] = "#FFF" }
        expectError("icon") { it.key(0, 0)["icon"] = "rocket-ship" }
    }

    @Test
    fun `requires an action on every key, structural action checks`() {
        expectError("keys[0].action") { it.key(0, 0).remove("action") }
        expectError("action") { it.key(0, 0)["action"] = json("""{"type":"launchMissiles"}""") }
        expectError("action") { it.key(0, 0)["action"] = JsonObject(emptyMap()) }
        expectError("action.mac") { it.key(0, 0)["action"] = json("""{"mac":{"mac":{"type":"text","text":"x"}}}""") }
        expectError("action.mac") { it.key(0, 0)["action"] = json("""{"mac":{"type":"bogus"}}""") }
        assertEquals(emptyList(), errorsFor(mutate { it.key(0, 0)["action"] = json("""{"mac":{"type":"openApp","app":"Safari"}}""") }))
    }

    @Test
    fun `limits multi nesting to depth 3`() {
        fun nest(depth: Int): JsonElement = if (depth == 0) leaf() else JsonObject(mapOf("type" to JsonPrimitive("multi"), "actions" to JsonArray(listOf(nest(depth - 1)))))
        assertEquals(emptyList(), errorsFor(mutate { it.key(0, 0)["action"] = nest(3) }))
        expectError("action") { it.key(0, 0)["action"] = nest(4) }
        expectError("action") { it.key(0, 0)["action"] = json("""{"type":"multi","actions":[]}""") }
    }

    @Test
    fun `v1_4 key kinds - folders, back keys, gestures, toggles, live keys`() {
        val profile = json(
            """
            {"name":"T","columns":2,"rows":2,"pages":[
              {"id":"main","name":"Main","keys":[
                {"id":"f","slot":0,"label":"Apps","folder":"apps"},
                {"id":"g","slot":1,"label":"G","action":{"type":"text","text":"t"},"holdAction":{"type":"text","text":"h"},"doubleAction":{"type":"text","text":"d"}},
                {"id":"t","slot":2,"label":"Mute","toggle":{"builtin":"mute"}},
                {"id":"l","slot":3,"label":"CPU","live":{"source":"cpu"}}
              ]},
              {"id":"apps","name":"Apps","hidden":true,"keys":[{"id":"b","slot":0,"label":"Back","back":true}]}
            ]}
            """.trimIndent(),
        )
        val config = ok(profile)
        assertTrue(config.pages[1].hidden)
        assertEquals("apps", config.findKey("f")?.folder)
        assertTrue(config.findKey("b")!!.back)

        // A folder must open a hidden page; back keys only on hidden pages; one visible page at least.
        val notHidden = Json.parseToJsonElement(profile.toString().replace("\"hidden\":true", "\"hidden\":false"))
        val errors = errorsFor(notHidden)
        assertTrue(errors.any { it.startsWith("pages[0].keys[0].folder") }, errors.toString())
        assertTrue(errors.any { it.startsWith("pages[1].keys[0].back") }, errors.toString())
        expectError("pages") { p -> p.page(0)["hidden"] = true }
        expectError("keys[0].toggle") { it.key(0, 0)["toggle"] = json("""{"builtin":"mute"}""") }
        expectError("holdAction") { p -> p.key(0, 0)["folder"] = "x"; p.key(0, 0).remove("action"); p.key(0, 0)["holdAction"] = leaf() }
    }

    @Test
    fun `snippet references must exist`() {
        expectError("keys[0].action") { it.key(0, 0)["action"] = json("""{"type":"snippet","snippet":"sig"}""") }
        assertEquals(emptyList(), errorsFor(mutate { p -> p.key(0, 0)["action"] = json("""{"type":"snippet","snippet":"sig"}"""); p["snippets"] = json("""[{"id":"sig","name":"S","text":"x"}]""") }))
    }

    @Test
    fun `toWireProfile strips actions and unknown fields, derives icons`() {
        val raw = mutate { p ->
            p.key(0, 0)["secretNote"] = "do not leak"
            p.page(0)["internal"] = true
        }
        val wire = toWireProfile(ok(raw))
        val text = RemoteProtocol.encode(ServerMessage.Layout(wire))
        assertFalse(text.contains("action"), text)
        assertFalse(text.contains("do not leak"))
        assertFalse(text.contains("internal"))
        assertEquals(KeyDto(id = "k1", slot = 0, label = "One", icon = "text", glyph = "⏺", background = "#C9303A", foreground = "#ffffff"), wire.pages[0].keys[0])
        assertEquals(KeyDto(id = "k2", slot = 5, label = "", icon = "globe"), wire.pages[0].keys[1])
        val k2 = Json.parseToJsonElement(text).jsonObject.getValue("profile").jsonObject.getValue("pages").jsonArray[0].jsonObject.getValue("keys").jsonArray[1]
        assertEquals(json("""{"id":"k2","slot":5,"label":"","icon":"globe"}"""), k2, "absent fields are left out on the wire")
    }

    @Test
    fun `toWireProfile strips actions from the bundled example`() {
        val config = assertIs<ConfigResult.Ok>(parseConfigText(DesktopCompanion.bundledExampleProfile())).config
        val text = RemoteProtocol.encode(ServerMessage.Layout(toWireProfile(config)))
        for (leak in listOf("action", "hotkey", "openApp", "https://")) assertFalse(text.contains(leak), leak)
    }

    @Test
    fun `toWireProfile - v1_4 fields`() {
        val config = ok(
            json(
                """
                {"name":"T","columns":2,"rows":2,"pages":[
                  {"id":"main","name":"Main","keys":[
                    {"id":"f","slot":0,"label":"Apps","folder":"apps"},
                    {"id":"g","slot":1,"label":"G","action":{"type":"hotkey","keys":["cmd","c"]},"holdAction":{"type":"text","text":"h"},"doubleAction":{"type":"text","text":"d"}},
                    {"id":"t","slot":2,"label":"Mute","toggle":{"builtin":"mute"}},
                    {"id":"l","slot":3,"label":"CPU","live":{"source":"cpu"}}
                  ]},
                  {"id":"apps","name":"Apps","hidden":true,"keys":[{"id":"b","slot":0,"label":"Back","back":true}]}
                ]}
                """.trimIndent(),
            ),
        )
        val layout = Json.parseToJsonElement(RemoteProtocol.encode(ServerMessage.Layout(toWireProfile(config, profileId = "default")))).jsonObject.getValue("profile").jsonObject
        assertEquals(JsonPrimitive("default"), layout["id"])
        val keys = layout.getValue("pages").jsonArray[0].jsonObject.getValue("keys").jsonArray
        assertEquals(json("""{"id":"f","slot":0,"label":"Apps","icon":"folder","folder":"apps"}"""), keys[0])
        assertEquals(json("""{"id":"g","slot":1,"label":"G","icon":"copy","gestures":["hold","double"]}"""), keys[1])
        assertEquals(json("""{"id":"t","slot":2,"label":"Mute","icon":"mute","toggle":true}"""), keys[2])
        assertEquals(json("""{"id":"l","slot":3,"label":"CPU","icon":"cpu"}"""), keys[3])
        val folderPage = layout.getValue("pages").jsonArray[1].jsonObject
        assertEquals(JsonPrimitive(true), folderPage["hidden"])
        assertEquals(json("""{"id":"b","slot":0,"label":"Back","icon":"back","back":true}"""), folderPage.getValue("keys").jsonArray[0])
    }

    @Test
    fun `findKey finds keys across pages`() {
        val config = ok(json(base))
        assertEquals("k2", config.findKey("k2")?.id)
        assertNull(config.findKey("nope"))
    }

    @Test
    fun `parseConfigText reports invalid JSON`() {
        assertIs<ConfigResult.Invalid>(parseConfigText("{ nope"))
    }

    @Test
    fun `key image - accepted sources are kept, the wire carries only the resolved hash`() {
        for (image in listOf("~/icons/obs.png", "/abs/x.png", "icons/x.ico", "C:\\icons\\x.png", "app:Spotify", "app:/Applications/Spotify.app")) {
            assertEquals(JsonPrimitive(image), ok(mutate { it.key(0, 0)["image"] = image }).pages[0].keys[0].image, image)
        }
        assertEquals(JsonNull, ok(mutate { it.key(0, 0)["image"] = null }).pages[0].keys[0].image)
        assertNull(ok(json(base)).pages[0].keys[0].image, "omitted = automatic openApp icon")
        val bad = listOf<Any>(42, true, JsonObject(emptyMap()), JsonArray(emptyList()), "", "   ", "a\nb", "app:", "app:   ", "app:${"x".repeat(257)}", "/${"x".repeat(1024)}")
        for (image in bad) {
            val errors = errorsFor(mutate { it.key(0, 0)["image"] = image })
            assertTrue(errors.any { it.startsWith("pages[0].keys[0].image") }, "$image → $errors")
        }
        val config = ok(mutate { it.key(0, 0)["image"] = "~/secret/dir/obs.png" })
        val hash = "ab".repeat(32)
        val wire = toWireProfile(config, mapOf("k1" to hash))
        assertEquals(hash, wire.pages[0].keys[0].image)
        assertNull(wire.pages[0].keys[1].image)
        assertFalse(RemoteProtocol.encode(ServerMessage.Layout(wire)).contains("secret"))
        assertFalse(RemoteProtocol.encode(ServerMessage.Layout(toWireProfile(config))).contains("image"))
        assertNull(wire.pages[0].keys[0].icon, "a key with a picture gets no derived icon")
    }

    @Test
    fun `derived icons follow the reference table`() {
        fun icon(action: String, platform: Platform = Platform.Unsupported) = deriveIcon(json(action).jsonObject, platform)
        assertEquals("play-pause", icon("""{"type":"media","command":"playPause"}"""))
        assertEquals("terminal", icon("""{"type":"shell","command":"ls"}"""))
        assertNull(icon("""{"type":"openApp","app":"Safari"}"""))
        assertEquals("screenshot", icon("""{"type":"hotkey","keys":["cmd","shift","4"]}"""))
        assertEquals("screenshot", icon("""{"type":"hotkey","keys":["ctrl","alt","s"]}"""))
        assertEquals("redo", icon("""{"type":"hotkey","keys":["ctrl","shift","z"]}"""))
        assertEquals("escape", icon("""{"type":"hotkey","keys":["escape"]}"""))
        assertEquals("keyboard", icon("""{"type":"hotkey","keys":["cmd","alt","q"]}"""))
        assertEquals("copy", icon("""{"type":"multi","actions":[{"type":"hotkey","keys":["cmd","c"]},{"type":"delay","ms":5},{"type":"hotkey","keys":["ctrl","c"]}]}"""))
        assertEquals("command", icon("""{"type":"multi","actions":[{"type":"hotkey","keys":["cmd","c"]},{"type":"text","text":"x"}]}"""))
        assertEquals("text", icon("""{"mac":{"type":"text","text":"x"},"windows":{"type":"shell","command":"x"}}""", Platform.Mac))
        assertEquals("terminal", icon("""{"mac":{"type":"text","text":"x"},"windows":{"type":"shell","command":"x"}}""", Platform.Windows))
        assertNull(icon("""{"windows":{"type":"shell","command":"x"}}""", Platform.Mac))
        assertEquals("mic-off", icon("""{"type":"meeting","command":"toggleMute"}"""))
        assertEquals("share", icon("""{"type":"sendFiles","to":"other"}"""))
        assertEquals(95, ICON_NAMES.size, "same list as icons.ts")
    }
}
