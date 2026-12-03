package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.protocol.RemoteProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Port of desktop-companion/src/strip/compose.test.ts. */
class StripComposerTest {
    private fun strip(json: String): StripConfig {
        val errors = mutableListOf<ValidationError>()
        return validateStripConfig(Json.parseToJsonElement(json), "touchStrip", errors, ReferenceActionValidator) ?: error(errors.toString())
    }

    private val sliders = mapOf(SliderId.Brightness to SliderState(0.5, 0.0625), SliderId.Volume to SliderState(0.42, 0.01))

    private fun input(
        config: StripConfig = StripConfig.DEFAULT,
        app: FrontmostAppInfo? = null,
        appImage: String? = null,
        images: Map<String, String> = emptyMap(),
        sliders: Map<SliderId, SliderState> = this.sliders,
    ) = ComposeInput(config, Platform.Mac, app, appImage, images, sliders)

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private val JsonElement.id get() = jsonObject["id"]!!.jsonPrimitive.content

    private fun JsonElement.str(key: String) = (this as JsonObject)[key]?.jsonPrimitive?.content

    @Test
    fun `builds Esc, the fallback region and the default control strip, calm and with icons`() {
        val (message, bindings, source) = composeStrip(input())
        assertEquals(RegionSource.Fallback, source)
        assertEquals(JsonNull, message.app)
        assertEquals(json("""{"kind":"button","id":"strip:esc","label":"esc","icon":"escape"}"""), message.escape)
        assertTrue(message.functionKeys)
        assertEquals(
            listOf("strip:track-previous" to "previous", "strip:track-play" to "play-pause", "strip:track-next" to "next"),
            message.items.map { it.id to it.str("icon") },
        )
        assertEquals(
            listOf(
                json("""{"kind":"slider","id":"strip:brightness","label":"Brightness","icon":"brightness","value":0.5,"step":0.0625}"""),
                json("""{"kind":"slider","id":"strip:volume","label":"Volume","icon":"volume","value":0.42,"step":0.01}"""),
                json("""{"kind":"button","id":"strip:mute","label":"Mute","icon":"mute"}"""),
                json("""{"kind":"button","id":"strip:playPause","label":"Play/Pause","icon":"play-pause"}"""),
            ),
            message.controls,
        )
        val text = RemoteProtocol.encode(message)
        assertFalse("glyph" in text || "background" in text || "action" in text, text)
        assertEquals(StripBinding.Action(json("""{"type":"hotkey","keys":["escape"]}""") as JsonObject, "esc"), bindings["strip:esc"])
        assertEquals(StripBinding.Slider(SliderId.Volume), bindings["strip:volume"])
        assertEquals(StripBinding.Action(json("""{"type":"media","command":"mute"}""") as JsonObject, "Mute"), bindings["strip:mute"])
    }

    @Test
    fun `follows the frontmost app - built-in defaults, with the app name and icon`() {
        val hash = "a".repeat(64)
        val (message, bindings, source) = composeStrip(input(app = FrontmostAppInfo("Safari", "com.apple.Safari"), appImage = hash))
        assertEquals(RegionSource.BuiltInApp, source)
        assertEquals(json("""{"name":"Safari","image":"$hash"}"""), message.app)
        assertEquals("strip:back", message.items[0].id)
        assertEquals("back", message.items[0].str("icon"))
        assertEquals(
            json("""{"mac":{"type":"hotkey","keys":["cmd","["]},"windows":{"type":"hotkey","keys":["alt","left"]}}"""),
            (bindings["strip:back"] as StripBinding.Action).action,
        )
    }

    @Test
    fun `the emoji scrubber has the emoji icon, at most 64 glyph entries, each pressable as text`() {
        val (message, bindings) = composeStrip(input(app = FrontmostAppInfo("Messages", "com.apple.MobileSMS")))
        val scrubber = message.items[0].jsonObject
        assertEquals("scrubber", scrubber.str("kind"))
        assertEquals("strip:emoji", scrubber.str("id"))
        assertEquals("emoji", scrubber.str("icon"))
        val entries = scrubber["items"]!!.jsonArray
        assertEquals(EMOJI.size, entries.size)
        assertTrue(entries.size in 20..64)
        assertEquals(json("""{"id":"strip:emoji/1","label":"","glyph":"${EMOJI[0]}"}"""), entries[0])
        assertEquals(StripBinding.Action(json("""{"type":"text","text":"${EMOJI[0]}"}""") as JsonObject, EMOJI[0]), bindings["strip:emoji/1"])
        assertNull(bindings["strip:emoji"], "the scrubber itself is not pressable")
    }

    @Test
    fun `profile apps beat built-in defaults, then profile items, builtInApps false skips the table`() {
        val config = strip(
            """{"items":[{"id":"hello","label":"Hello","action":{"type":"text","text":"hello"}}],
            "apps":{"com.apple.Safari":[{"id":"mine","label":"Mine","icon":"star","action":{"type":"text","text":"x"}}]}}""",
        )
        val safari = composeStrip(input(config, FrontmostAppInfo("Safari", "com.apple.Safari")))
        assertEquals(RegionSource.ProfileApp, safari.source)
        assertEquals(listOf("strip:mine"), safari.message.items.map { it.id })
        assertEquals(RegionSource.BuiltInApp, composeStrip(input(config, FrontmostAppInfo("Finder"))).source)
        val unknown = composeStrip(input(config, FrontmostAppInfo("Calculator")))
        assertEquals(RegionSource.ProfileItems, unknown.source)
        assertEquals(listOf(json("""{"kind":"button","id":"strip:hello","label":"Hello","icon":"text"}""")), unknown.message.items)
        assertEquals(RegionSource.ProfileItems, composeStrip(input(config.copy(builtInApps = false), FrontmostAppInfo("Finder"))).source)
    }

    @Test
    fun `honours escape, functionKeys and controls order, drops unavailable sliders and duplicate built-ins`() {
        val config = strip("""{"escape":false,"functionKeys":false,"controls":["next","volume","brightness"],"items":["next","emoji"]}""")
        val (message, bindings) = composeStrip(input(config, sliders = mapOf(SliderId.Volume to SliderState(1.0, 0.01))))
        assertEquals(JsonNull, message.escape)
        assertFalse(message.functionKeys)
        assertFalse("strip:esc" in bindings)
        assertEquals(listOf("strip:next", "strip:volume"), message.controls.map { it.id })
        // "next" is already in the control strip, so the app region doesn't repeat that id.
        assertEquals(listOf("strip:emoji"), message.items.map { it.id })
    }

    @Test
    fun `user items - images from the profile resolution, explicit glyph kept, colour kept`() {
        val config = strip(
            """{"items":[
              {"id":"obs","label":"OBS","glyph":"⏺","background":"#112233","image":"~/obs.png","action":{"type":"hotkey","keys":["cmd","shift","r"]}},
              {"id":"open","label":"Open","action":{"type":"openApp","app":"Notes"}}]}""",
        )
        val hash = "b".repeat(64)
        val (message) = composeStrip(input(config, images = mapOf(stripImageKey("items", "obs") to hash)))
        assertEquals(json("""{"kind":"button","id":"strip:obs","label":"OBS","glyph":"⏺","image":"$hash","background":"#112233"}"""), message.items[0])
        // openApp: no derived icon (it gets the app's real icon as its image).
        assertEquals(json("""{"kind":"button","id":"strip:open","label":"Open"}"""), message.items[1])
        assertEquals(listOf("strip:items/obs", "strip:items/open"), stripImageWants(config).map { it.key })
    }

    @Test
    fun `disabled is an empty strip with no bindings`() {
        val (message, bindings, source) = composeStrip(input(StripConfig.DEFAULT.copy(enabled = false)))
        assertEquals(EMPTY_STRIP, message)
        assertTrue(bindings.isEmpty())
        assertEquals(RegionSource.Disabled, source)
    }

    @Test
    fun `labels and counts stay within the spec limits`() {
        val apps = listOf(null, FrontmostAppInfo("Safari"), FrontmostAppInfo("Android Studio"), FrontmostAppInfo("Notes"), FrontmostAppInfo("Music"))
        for (app in apps) {
            val (message) = composeStrip(input(app = app))
            assertTrue(message.items.size <= StripLimits.MAX_ITEMS && message.controls.size <= StripLimits.MAX_CONTROLS)
            for (item in message.items + message.controls) assertTrue(item.str("label")!!.length <= StripLimits.MAX_LABEL, item.toString())
        }
    }

    @Test
    fun `the wire message round-trips through the protocol`() {
        val (message) = composeStrip(input(app = FrontmostAppInfo("Safari")))
        assertEquals(message, RemoteProtocol.decode(RemoteProtocol.encode(message)))
    }
}
