package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.ActionParams
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.snippets.SnippetConfig
import dev.youdroid.mobideck.desktop.server.snippets.snippetList
import dev.youdroid.mobideck.desktop.server.snippets.snippetUsage
import dev.youdroid.mobideck.desktop.server.snippets.validateSnippets
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Port of desktop-companion/src/snippets/edit.test.ts (snippet library edits and "Add clipboard
 * page", each re-validated like any other edit) and the `validateSnippets` cases of config.test.ts.
 */
class SnippetEditsTest {
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun base(extra: String = ""): JsonObject = json(
        """{"name":"P","columns":3,"rows":2,"pages":[{"id":"main","name":"Main","keys":[{"id":"k","slot":0,"label":"K","action":{"type":"text","text":"x"}}]}]$extra}""",
    ) as JsonObject

    private fun ok(profile: JsonObject, edit: ProfileEdit): JsonObject {
        val out = ProfileEdits.apply(profile, edit, Platform.Mac)
        return assertIs<EditOutcome.Ok>(out, (out as? EditOutcome.Failed)?.message).profile
    }

    private fun refused(profile: JsonObject, edit: ProfileEdit): String = assertIs<EditOutcome.Failed>(ProfileEdits.apply(profile, edit, Platform.Mac)).message

    // ---- snippets/config.test.ts `validateSnippets` ----

    @Test
    fun `validateSnippets accepts a library and rejects duplicates, bad ids and bad templates`() {
        val errors = mutableListOf<ValidationError>()
        assertEquals(listOf(SnippetConfig("a", "A", "x {date}")), validateSnippets(json("""[{"id":"a","name":"A","text":"x {date}"}]"""), "s", errors))
        assertEquals(emptyList(), errors)
        for (bad in listOf(
            """[{"id":"a","name":"A","text":"x"},{"id":"a","name":"B","text":"y"}]""",
            """[{"id":"has space","name":"A","text":"x"}]""",
            """[{"id":"a","name":"","text":"x"}]""",
            """[{"id":"a","name":"A","text":""}]""",
            """[{"id":"a","name":"A","text":"{oops}"}]""",
            """"not an array"""",
        )) {
            val errs = mutableListOf<ValidationError>()
            assertNull(validateSnippets(json(bad), "s", errs), bad)
            assertTrue(errs.isNotEmpty(), bad)
        }
    }

    @Test
    fun `the profile loader validates the library as config ts does`() {
        val invalid = validateProfileConfig(base(""","snippets":[{"id":"s","name":"","text":"x"}]"""))
        val errors = assertIs<ConfigResult.Invalid>(invalid).errors
        assertEquals(listOf("snippets[0].name"), errors.map { it.path })
        val tooMany = JsonArray((1..101).map { json("""{"id":"s$it","name":"S","text":"x"}""") })
        assertIs<ConfigResult.Invalid>(validateProfileConfig(JsonObject(base() + ("snippets" to tooMany))))
        assertIs<ConfigResult.Ok>(validateProfileConfig(base(""","snippets":[{"id":"s","name":"S","text":"Hi {clipboard}","note":"mine"}]""")))
    }

    // ---- snippets/edit.test.ts ----

    @Test
    fun `adds snippets with ids from their names (unique) normalising CRLF`() {
        var p = ok(base(), ProfileEdit.SetSnippet(null, " Email  sign-off ", "Best,\r\nAhmad {date}"))
        p = ok(p, ProfileEdit.SetSnippet(null, "Email sign-off", "Again"))
        assertEquals(
            json("""[{"id":"email-sign-off","name":"Email sign-off","text":"Best,\nAhmad {date}"},{"id":"email-sign-off-2","name":"Email sign-off","text":"Again"}]"""),
            p["snippets"],
        )
    }

    @Test
    fun `changes an existing snippet in place and keeps unknown fields`() {
        val p = ok(base(""","snippets":[{"id":"s","name":"Old","text":"old","note":"mine"}]"""), ProfileEdit.SetSnippet("s", "New", "new {time}"))
        assertEquals(json("""[{"id":"s","name":"New","text":"new {time}","note":"mine"}]"""), p["snippets"])
    }

    @Test
    fun `refuses bad names, empty or invalid text, unknown placeholders and unknown ids`() {
        refused(base(), ProfileEdit.SetSnippet(null, "  ", "x"))
        refused(base(), ProfileEdit.SetSnippet(null, "x".repeat(33), "x"))
        refused(base(), ProfileEdit.SetSnippet(null, "A", "   "))
        refused(base(), ProfileEdit.SetSnippet(null, "A", "x".repeat(2001)))
        assertEquals("The text contains control characters.", refused(base(), ProfileEdit.SetSnippet(null, "A", "bell\u0007")))
        assertTrue(refused(base(), ProfileEdit.SetSnippet(null, "A", "Hi {name}")).contains("placeholder"))
        assertEquals("That snippet no longer exists.", refused(base(), ProfileEdit.SetSnippet("nope", "A", "x")))
        // Tabs and newlines are text, not control characters.
        ok(base(), ProfileEdit.SetSnippet(null, "A", "line\nline\ttab"))
    }

    @Test
    fun `a full library refuses a new snippet`() {
        val full = JsonArray((1..100).map { json("""{"id":"s$it","name":"S","text":"x"}""") })
        assertEquals("A profile can have at most 100 snippets.", refused(JsonObject(base() + ("snippets" to full)), ProfileEdit.SetSnippet(null, "One more", "x")))
    }

    @Test
    fun `removes an unused snippet and refuses one a key or a multi step still uses`() {
        val used = json(
            """{"name":"P","columns":3,"rows":2,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"k","slot":0,"label":"K","action":{"type":"multi","delayMs":0,"actions":[{"type":"snippet","snippet":"s"}]}}]}],
              "snippets":[{"id":"s","name":"S","text":"x"},{"id":"t","name":"T","text":"y"}]}""",
        ) as JsonObject
        assertEquals(1, snippetUsage(used, "s"))
        assertTrue(refused(used, ProfileEdit.RemoveSnippet("s")).contains("used by a key"))
        val p = ok(used, ProfileEdit.RemoveSnippet("t"))
        assertEquals(json("""[{"id":"s","name":"S","text":"x"}]"""), p["snippets"])
        val last = ok(base(""","snippets":[{"id":"t","name":"T","text":"y"}]"""), ProfileEdit.RemoveSnippet("t"))
        assertFalse("snippets" in last)
        refused(base(), ProfileEdit.RemoveSnippet("nope"))
        refused(base(), ProfileEdit.RemoveSnippet("../x"))
    }

    @Test
    fun `snippetUsage counts every gesture and ignores the library itself`() {
        val profile = json(
            """{"pages":[{"keys":[{"action":{"type":"snippet","snippet":"s"},"holdAction":{"type":"snippet","snippet":"s"}}]}],
                "touchStrip":{"items":[{"action":{"mac":{"type":"snippet","snippet":"s"}}}]},
                "snippets":[{"type":"snippet","snippet":"s"}]}""",
        )
        assertEquals(3, snippetUsage(profile, "s"))
        assertEquals(0, snippetUsage(profile, "other"))
        val message = refused(
            json("""{"name":"P","columns":2,"rows":1,"pages":[{"id":"m","name":"M","keys":[
              {"id":"a","slot":0,"label":"A","action":{"type":"snippet","snippet":"s"}},
              {"id":"b","slot":1,"label":"B","action":{"type":"text","text":"x"},"doubleAction":{"type":"snippet","snippet":"s"}}]}],
              "snippets":[{"id":"s","name":"S","text":"x"}]}""") as JsonObject,
            ProfileEdit.RemoveSnippet("s"),
        )
        assertEquals("This snippet is used by 2 keys. Change or remove those keys first.", message)
    }

    @Test
    fun `a snippet key made from the catalogue validates only when the snippet exists`() {
        val catalog = dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog()
        val context = object : dev.youdroid.mobideck.desktop.server.catalog.CatalogContext {
            override val platform = Platform.Mac
        }
        val built = catalog.build("snippet", ActionParams(snippet = "sig", label = "Sig"), context)
        val key = assertIs<dev.youdroid.mobideck.desktop.server.catalog.CatalogBuild.Built>(built).key
        refused(base(), ProfileEdit.AddKey("main", key))
        val p = ok(base(""","snippets":[{"id":"sig","name":"Sig","text":"x"}]"""), ProfileEdit.AddKey("main", key))
        assertEquals(2, p["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray.size)
    }

    @Test
    fun `snippetList lists a valid library for the window`() {
        assertEquals(
            listOf(SnippetConfig("a", "A", "x"), SnippetConfig("b", "B", "y")),
            snippetList(json("""[{"id":"a","name":"A","text":"x"},{"id":"b","name":"B","text":"y","extra":1}]""")),
        )
        assertEquals(emptyList(), snippetList(null))
    }

    // ---- clipboard/page-edit.ts (edit.test.ts "add clipboard page") ----

    @Test
    fun `adds a page of pasteClip keys - as many as fit, default 8`() {
        val out = assertIs<EditOutcome.Ok>(ProfileEdits.apply(base(), ProfileEdit.AddClipboardPage(), Platform.Mac))
        assertEquals("clipboard", out.pageId)
        val page = out.profile["pages"]!!.jsonArray[1].jsonObject
        assertEquals("Clipboard", (page["name"] as kotlinx.serialization.json.JsonPrimitive).content)
        val keys = page["keys"]!!.jsonArray
        assertEquals(6, keys.size) // 3 × 2 grid
        assertEquals(json("""{"id":"clip-1","slot":0,"label":"Clip 1","icon":"clipboard","action":{"type":"pasteClip","index":0}}"""), keys[0])
        assertEquals(json("""{"type":"pasteClip","index":5}"""), keys[5].jsonObject["action"])
    }

    @Test
    fun `a second clipboard page gets a unique name and ids`() {
        val once = ok(base(), ProfileEdit.AddClipboardPage(2))
        val twice = ok(once, ProfileEdit.AddClipboardPage(2))
        val page = twice["pages"]!!.jsonArray[2].jsonObject
        assertEquals("\"Clipboard 2\"", page["name"].toString())
        assertEquals("\"clipboard-2\"", page["id"].toString())
        assertEquals(listOf("clip-1-2", "clip-2-2"), page["keys"]!!.jsonArray.map { (it.jsonObject["id"] as kotlinx.serialization.json.JsonPrimitive).content })
    }

    @Test
    fun `refuses a bad count or a profile with no room for another page`() {
        assertEquals("Choose 1–20 clipboard keys.", refused(base(), ProfileEdit.AddClipboardPage(0)))
        refused(base(), ProfileEdit.AddClipboardPage(21))
        val pages = JsonArray((1..20).map { json("""{"id":"p$it","name":"P$it","keys":[]}""") })
        assertNotNull(refused(JsonObject(base() + ("pages" to pages)), ProfileEdit.AddClipboardPage()))
    }
}
