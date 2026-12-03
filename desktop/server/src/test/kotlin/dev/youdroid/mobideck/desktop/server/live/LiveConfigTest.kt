package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.StructuralActionValidator
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Port of desktop-companion/src/live/config.test.ts, plus the loader calling it (config.ts validateKey). */
class LiveConfigTest {
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun `every live source and toggle builtin validates on its own`() {
        for (source in LiveSourceId.entries) {
            val errors = mutableListOf<ValidationError>()
            assertEquals(LiveKeyConfig(source), validateLiveConfig(json("""{"source":"${source.wire}"}"""), "live", errors))
            assertEquals(emptyList(), errors)
        }
        for (builtin in ToggleBuiltinId.entries) {
            val errors = mutableListOf<ValidationError>()
            assertEquals(ToggleConfig.Builtin(builtin), validateToggleConfig(json("""{"builtin":"${builtin.wire}"}"""), "toggle", errors, StructuralActionValidator))
            assertEquals(emptyList(), errors)
        }
    }

    @Test
    fun `rejects non-objects and options of other sources`() {
        for ((value, path) in listOf(
            "\"cpu\"" to "live",
            """{"source":"battery","seconds":true}""" to "live.seconds",
            """{"source":"clock","seconds":"yes"}""" to "live.seconds",
            """{"source":"nowPlaying","artwork":1}""" to "live.artwork",
            """{"source":"unreadMail","app":""}""" to "live.app",
            """{"source":"cpu","intervalMs":1.5}""" to "live.intervalMs",
            """{"source":"cpu","intervalMs":999}""" to "live.intervalMs",
            """{"source":"gpu"}""" to "live.source",
        )) {
            val errors = mutableListOf<ValidationError>()
            assertNull(validateLiveConfig(json(value), "live", errors), value)
            assertTrue(errors.any { it.path == path }, "$errors should include $path")
        }
    }

    @Test
    fun `options of the right source are kept`() {
        val errors = mutableListOf<ValidationError>()
        assertEquals(
            LiveKeyConfig(LiveSourceId.Clock, intervalMs = 5_000, format = ClockFormat.H12, seconds = true),
            validateLiveConfig(json("""{"source":"clock","intervalMs":5000,"format":"12h","seconds":true}"""), "live", errors),
        )
        assertEquals(LiveKeyConfig(LiveSourceId.UnreadMail, app = "Outlook"), validateLiveConfig(json("""{"source":"unreadMail","app":"Outlook"}"""), "live", errors))
        assertEquals(LiveKeyConfig(LiveSourceId.NowPlaying, artwork = false), validateLiveConfig(json("""{"source":"nowPlaying","artwork":false}"""), "live", errors))
        assertEquals(emptyList(), errors)
    }

    @Test
    fun `toggle look fields are validated`() {
        val errors = mutableListOf<ValidationError>()
        assertEquals(
            ToggleConfig.Builtin(ToggleBuiltinId.Mute, onLabel = "Muted", onIcon = "mute"),
            validateToggleConfig(json("""{"builtin":"mute","onLabel":"Muted","onIcon":"mute"}"""), "t", errors, StructuralActionValidator),
        )
        assertNull(validateToggleConfig(json("""{"builtin":"mute","onLabel":"${"x".repeat(25)}"}"""), "t", errors, StructuralActionValidator))
        assertNull(validateToggleConfig(json("\"mute\""), "t", errors, StructuralActionValidator))
        assertNull(validateToggleConfig(json("""{"builtin":"mute","onIcon":"no-such-icon"}"""), "t", errors, StructuralActionValidator))
        assertTrue(errors.any { it.path == "t.onIcon" })
    }

    @Test
    fun `custom toggles need both actions, valid ones, and not a builtin too`() {
        val ok = validateToggleConfig(json("""{"on":{"type":"text","text":"on"},"off":{"type":"text","text":"off"},"onLabel":"ON"}"""), "t", mutableListOf(), StructuralActionValidator)
        assertIs<ToggleConfig.Custom>(ok)
        assertEquals("ON", ok.onLabel)
        assertEquals(JsonPrimitive("on"), ok.on["text"])
        for ((value, path) in listOf(
            """{"on":{"type":"text","text":"on"}}""" to "t",
            """{"on":{"type":"nope"},"off":{"type":"text","text":"off"}}""" to "t.on",
            """{"builtin":"mute","on":{"type":"text","text":"on"},"off":{"type":"text","text":"off"}}""" to "t",
            """{"builtin":"volume"}""" to "t.builtin",
        )) {
            val errors = mutableListOf<ValidationError>()
            assertNull(validateToggleConfig(json(value), "t", errors, StructuralActionValidator), value)
            assertTrue(errors.any { it.path == path }, "$errors should include $path")
        }
    }

    @Test
    fun `the profile loader validates live and toggle blocks and keeps them as written`() {
        fun profile(key: String) = """{"name":"T","columns":2,"rows":1,"pages":[{"id":"p","name":"P","keys":[$key]}]}"""
        val bad = parseConfigText(profile("""{"id":"c","slot":0,"label":"C","live":{"source":"clock","artwork":true}}"""))
        assertIs<ConfigResult.Invalid>(bad)
        assertEquals(listOf("pages[0].keys[0].live.artwork"), bad.errors.map { it.path })
        val badToggle = parseConfigText(profile("""{"id":"t","slot":0,"label":"T","toggle":{"builtin":"lights"}}"""))
        assertIs<ConfigResult.Invalid>(badToggle)
        assertEquals(listOf("pages[0].keys[0].toggle.builtin"), badToggle.errors.map { it.path })

        val good = parseConfigText(profile("""{"id":"c","slot":0,"label":"C","live":{"source":"clock","format":"12h","futureField":1}}"""))
        assertIs<ConfigResult.Ok>(good)
        val raw = good.config.findKey("c")!!.live!!
        assertEquals(JsonPrimitive(1), raw["futureField"], "unknown keys survive (the Electron build may write newer fields)")
        assertEquals(LiveKeyConfig(LiveSourceId.Clock, format = ClockFormat.H12), liveConfigOf(raw))
    }

    @Test
    fun `typed readers of a key's blocks`() {
        assertNull(liveConfigOf(null))
        assertNull(toggleConfigOf(null))
        assertEquals(
            ToggleConfig.Custom(json("""{"type":"text","text":"a"}""").jsonObject, json("""{"type":"text","text":"b"}""").jsonObject),
            toggleConfigOf(json("""{"on":{"type":"text","text":"a"},"off":{"type":"text","text":"b"}}""").jsonObject),
        )
    }
}
