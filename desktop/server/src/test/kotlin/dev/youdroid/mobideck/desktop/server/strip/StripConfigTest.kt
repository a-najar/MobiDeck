package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Port of desktop-companion/src/strip/config.test.ts. */
class StripConfigTest {
    private fun validate(json: String): Pair<StripConfig?, List<ValidationError>> {
        val errors = mutableListOf<ValidationError>()
        val config = validateStripConfig(Json.parseToJsonElement(json), "touchStrip", errors, ReferenceActionValidator)
        return config to errors
    }

    private val back = """{"id":"back","label":"Back","icon":"back","action":{"type":"hotkey","keys":["cmd","["]}}"""

    private fun backWith(extra: String) = back.dropLast(1) + ",$extra}"

    @Test
    fun `fills defaults for an empty block`() {
        val (config, errors) = validate("{}")
        assertEquals(emptyList(), errors)
        assertEquals(StripConfig.DEFAULT, config)
        assertEquals(listOf(ControlId.Brightness, ControlId.Volume, ControlId.Mute, ControlId.PlayPause), config!!.controls)
    }

    @Test
    fun `accepts flags, controls in order, items, built-in names and per-app lists`() {
        val (config, errors) = validate(
            """{"enabled":false,"escape":false,"functionKeys":false,"builtInApps":false,"controls":["volume","next"],
            "items":[$back,"emoji",{"id":"faces","kind":"scrubber","label":"Faces","icon":"emoji","items":[{"glyph":"🙂","action":{"type":"text","text":"🙂"}}]}],
            "apps":{"Safari":[$back],"com.apple.Notes":["emoji"]},"futureField":1}""",
        )
        assertEquals(emptyList(), errors)
        config!!
        assertEquals(false, config.enabled)
        assertEquals(false, config.escape)
        assertEquals(false, config.functionKeys)
        assertEquals(false, config.builtInApps)
        assertEquals(listOf(ControlId.Volume, ControlId.Next), config.controls)
        val kinds = config.items!!.map {
            when (it) {
                is StripButtonConfig -> "button"
                is StripBuiltinRef -> "builtin"
                is StripScrubberConfig -> "scrubber"
            } to it.id
        }
        assertEquals(listOf("button" to "back", "builtin" to "emoji", "scrubber" to "faces"), kinds)
        assertEquals(listOf("Safari", "com.apple.Notes"), config.apps.map { it.match })
    }

    @Test
    fun `defaults an item kind to button and keeps its action`() {
        val (config, _) = validate("""{"items":[{"id":"x","label":"X","action":{"type":"text","text":"x"}}]}""")
        val item = assertIs<StripButtonConfig>(config!!.items!!.single())
        assertEquals(Json.parseToJsonElement("""{"type":"text","text":"x"}"""), item.action)
    }

    @Test
    fun `a JSON null kind or label counts as absent`() {
        val (config, errors) = validate("""{"items":[{"id":"x","kind":null,"label":null,"icon":"text","action":{"type":"text","text":"x"}}]}""")
        assertEquals(emptyList(), errors)
        assertEquals("", assertIs<StripButtonConfig>(config!!.items!!.single()).label)
    }

    @Test
    fun `rejects bad blocks at the reference paths`() {
        val tooManyItems = (0 until 13).joinToString(",", "[", "]") { back.replace("\"id\":\"back\"", "\"id\":\"b$it\"") }
        val bad = listOf(
            Triple("non-object", "\"yes\"", "touchStrip"),
            Triple("flag type", """{"escape":"no"}""", "touchStrip.escape"),
            Triple("unknown control", """{"controls":["siri"]}""", "touchStrip.controls[0]"),
            Triple("duplicate control", """{"controls":["volume","volume"]}""", "touchStrip.controls[1]"),
            Triple("too many controls", """{"controls":["brightness","volume","mute","playPause","previous","next","next"]}""", "touchStrip.controls"),
            Triple("too many items", """{"items":$tooManyItems}""", "touchStrip.items"),
            Triple("bad icon", """{"items":[${back.replace("\"icon\":\"back\"", "\"icon\":\"rocket\"")}]}""", "touchStrip.items[0].icon"),
            Triple("reserved id", """{"items":[${back.replace("\"id\":\"back\"", "\"id\":\"volume\"")}]}""", "touchStrip.items[0].id"),
            Triple("reserved esc", """{"items":[${back.replace("\"id\":\"back\"", "\"id\":\"esc\"")}]}""", "touchStrip.items[0].id"),
            Triple("duplicate id", """{"items":[$back,$back]}""", "touchStrip.items[1]"),
            Triple("unknown built-in", """{"items":["siri"]}""", "touchStrip.items[0]"),
            Triple("slider kind", """{"items":[${backWith("\"kind\":\"slider\"")}]}""", "touchStrip.items[0].kind"),
            Triple("missing action", """{"items":[{"id":"x","label":"X"}]}""", "touchStrip.items[0].action"),
            Triple("bad action", """{"items":[{"id":"x","label":"X","action":{"type":"hotkey","keys":["hyper"]}}]}""", "touchStrip.items[0].action"),
            Triple("long label", """{"items":[${back.replace("\"label\":\"Back\"", "\"label\":\"${"x".repeat(25)}\"")}]}""", "touchStrip.items[0].label"),
            Triple("bad colour", """{"items":[${backWith("\"background\":\"red\"")}]}""", "touchStrip.items[0].background"),
            Triple("bad image", """{"items":[${backWith("\"image\":\"app:\"")}]}""", "touchStrip.items[0].image"),
            Triple("empty scrubber", """{"items":[{"id":"s","kind":"scrubber","label":"S","items":[]}]}""", "touchStrip.items[0].items"),
            Triple("scrubber entry without action", """{"items":[{"id":"s","kind":"scrubber","label":"S","items":[{"glyph":"a"}]}]}""", "touchStrip.items[0].items[0].action"),
            Triple(
                "scrubber with its own action",
                """{"items":[{"id":"s","kind":"scrubber","label":"S","action":{"type":"text","text":"a"},"items":[{"glyph":"a","action":{"type":"text","text":"a"}}]}]}""",
                "touchStrip.items[0].action",
            ),
            Triple("apps not an object", """{"apps":[]}""", "touchStrip.apps"),
            Triple("empty app key", """{"apps":{" ":[$back]}}""", "touchStrip.apps[\" \"]"),
            Triple("bad app item", """{"apps":{"Safari":[${back.replace("\"icon\":\"back\"", "\"icon\":\"nope\"")}]}}""", "touchStrip.apps[\"Safari\"][0].icon"),
        )
        for ((name, input, path) in bad) {
            val (config, errors) = validate(input)
            assertNull(config, name)
            assertTrue(errors.any { it.path == path }, "$name: $errors")
        }
    }

    @Test
    fun `is validated as part of profile json, and absent means built-in defaults`() {
        val profile = """{"name":"P","columns":1,"rows":1,"pages":[{"id":"p","name":"P","keys":[]}]"""
        val plain = assertIs<ConfigResult.Ok>(validateProfileConfig(Json.parseToJsonElement("$profile}")))
        assertNull(plain.config.touchStrip)
        assertEquals(StripConfig.DEFAULT, stripConfigOf(plain.config))
        val withStrip = assertIs<ConfigResult.Ok>(validateProfileConfig(Json.parseToJsonElement("""$profile,"touchStrip":{"escape":false,"later":1}}""")))
        assertEquals(false, stripConfigOf(withStrip.config).escape)
        // The raw block (with its unknown keys) is what the profile keeps.
        assertEquals(JsonPrimitive(1), withStrip.config.touchStrip!!.jsonObject["later"])
        val broken = assertIs<ConfigResult.Invalid>(validateProfileConfig(Json.parseToJsonElement("""$profile,"touchStrip":{"controls":["x"]}}""")))
        assertEquals("touchStrip.controls[0]", broken.errors.first().path)
    }

    @Test
    fun `controls know their slider`() {
        assertEquals(SliderId.Volume, ControlId.Volume.slider)
        assertNull(ControlId.Mute.slider)
        assertNotNull(ControlId.fromWire("playPause"))
        assertNull(ControlId.fromWire("siri"))
    }
}
