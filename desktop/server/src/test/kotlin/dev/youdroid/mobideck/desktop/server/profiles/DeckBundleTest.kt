package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.images.encodeRgbaPng
import dev.youdroid.mobideck.desktop.server.images.sha256Hex
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Ports profiles/bundle.test.ts. */
class DeckBundleTest {
    private val png = encodeRgbaPng(2, 2, ByteArray(16) { 200.toByte() })
    private val hash = sha256Hex(png)
    private val b64 = Base64.getEncoder().encodeToString(png)

    private fun bundle(profileExtra: String = "", images: String = """{"$hash":"$b64"}"""): JsonObject = Json.parseToJsonElement(
        """
        {"format":"mobideck-deck","version":1,"exportedAt":"2026-12-01T10:00:00Z",
         "profile":{"name":"Shared","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[
           {"id":"pic","slot":0,"label":"Pic","image":"bundle:$hash","action":{"type":"shell","command":"echo hi"}},
           {"id":"app","slot":1,"label":"App","action":{"type":"multi","actions":[{"type":"openApp","app":"Notes"}]}}
         ]}]$profileExtra},
         "images":$images}
        """.trimIndent(),
    ).jsonObject

    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    @Test
    fun `accepts a valid deck, verifies images and lists risky actions`() {
        val result = assertIs<BundleResult.Ok>(validateDeckBundle(bundle()))
        assertEquals(listOf(hash), result.bundle.images.keys.toList())
        assertEquals(
            listOf(
                RiskyAction("pages[0].keys[0].action", RiskyAction.Kind.Shell, "echo hi"),
                RiskyAction("pages[0].keys[1].action.actions[0]", RiskyAction.Kind.OpenApp, "Notes"),
            ),
            result.bundle.risky,
        )
        assertIs<BundleResult.Ok>(parseDeckBundle(bundle().toString()))
    }

    @Test
    fun `rejects wrong format or version, tampered or missing images, and invalid profiles`() {
        val cases: List<JsonElement> = listOf(
            bundle().with("format", JsonPrimitive("other")),
            bundle().with("version", JsonPrimitive(2)),
            bundle().with("version", JsonPrimitive("1")),
            bundle(images = """{"$hash":"${Base64.getEncoder().encodeToString("not the png".toByteArray())}"}"""),
            bundle(images = "{}"),
            bundle(images = """{"NOTAHASH":"$b64"}"""),
            bundle(images = """{"$hash":"not base64!"}"""),
            bundle(profileExtra = ""","columns":99"""),
            bundle().with("profile", JsonPrimitive("x")),
            Json.parseToJsonElement("[]"),
        )
        for (case in cases) assertIs<BundleResult.Invalid>(validateDeckBundle(case), case.toString().take(120))
        assertIs<BundleResult.Invalid>(parseDeckBundle("{"))
        assertIs<BundleResult.Invalid>(parseDeckBundle(" ".repeat(8 * 1024 * 1024 + 1)))
    }

    @Test
    fun `a missing bundle image is reported at its key`() {
        val result = assertIs<BundleResult.Invalid>(validateDeckBundle(bundle(images = "{}")))
        assertEquals("profile.pages[0].keys[0].image", result.errors.single().path)
    }

    @Test
    fun `touch strip buttons, scrubber entries, toggles and gestures count as risky`() {
        val strip = ""","touchStrip":{"items":[{"id":"run","label":"Run","action":{"type":"shell","command":"make"}},
            {"id":"scrub","kind":"scrubber","label":"S","items":[{"id":"a","label":"A","action":{"type":"openApp","app":"Mail"}}]}, "volume"],
            "apps":{"Safari":[{"id":"shot","label":"Shot","action":{"type":"openApp","app":"Screenshot"}}]}}"""
        val result = assertIs<BundleResult.Ok>(validateDeckBundle(bundle(profileExtra = strip)))
        assertEquals(
            listOf(
                "touchStrip.items[0].action" to "make",
                "touchStrip.items[1].items[0].action" to "Mail",
                "touchStrip.apps[\"Safari\"][0].action" to "Screenshot",
            ),
            result.bundle.risky.filter { it.path.startsWith("touchStrip") }.map { it.path to it.detail },
        )
    }

    @Test
    fun `rewriteImageFields visits keys and strip buttons with their paths`() {
        val profile = Json.parseToJsonElement(
            """{"pages":[{"keys":[{"id":"a","image":"x.png"},{"id":"b"}]}],"touchStrip":{"items":[{"image":"y.png"}],"apps":{"Safari":[{"image":"z.png"}]}}}""",
        ).jsonObject
        val seen = mutableListOf<String>()
        val rewritten = rewriteImageFields(profile) { value, path ->
            seen += path
            if (value == null) ImageField.Keep else ImageField.Remove
        }
        assertEquals(
            listOf("pages[0].keys[0].image", "pages[0].keys[1].image", "touchStrip.items[0].image", "touchStrip.apps[\"Safari\"][0].image"),
            seen,
        )
        assertEquals("""{"pages":[{"keys":[{"id":"a"},{"id":"b"}]}],"touchStrip":{"items":[{}],"apps":{"Safari":[{}]}}}""", rewritten.toString())
    }
}
