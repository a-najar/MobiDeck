package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Port of desktop-companion/src/profile-editor.test.ts (applyEdit + helpers) and the folder cases of follow/editor. */
class ProfileEditsTest {
    private val safari = AppChoice("Safari", "/Applications/Safari.app")

    /** 2×2 grid; unknown fields at every level must survive edits. */
    private val base: JsonObject = json(
        """
        {"name":"Deck","columns":2,"rows":2,"x_custom":{"keep":true},"pages":[
          {"id":"main","name":"Main","x_page":1,"keys":[
            {"id":"play","slot":0,"label":"Play","glyph":"⏯","background":"#112233","x_key":"keep","action":{"type":"media","command":"playPause"}},
            {"id":"notes","slot":1,"label":"Notes","image":"app:Notes","action":{"mac":{"type":"openApp","app":"Notes"},"windows":{"type":"openApp","app":"notepad"}}}
          ]},
          {"id":"empty","name":"Empty","keys":[]}
        ]}
        """,
    )

    private val full: JsonObject = base.withKeys(0) { keys ->
        keys + json("""{"id":"k2","slot":2,"label":"2","action":{"type":"openUrl","url":"https://a.example"}}""") +
            json("""{"id":"k3","slot":3,"label":"3","action":{"type":"openUrl","url":"https://b.example"}}""")
    }

    private val muteKey = NewKey("sound-mute", "Mute", icon = "mute", action = json("""{"type":"media","command":"mute"}"""))
    private val snipKey = NewKey(
        "system-screenshot",
        "Screenshot",
        icon = "screenshot",
        noImage = true,
        action = json("""{"mac":{"type":"hotkey","keys":["cmd","shift","4"]},"windows":{"type":"openApp","app":"ms-screenclip:"}}"""),
    )

    private fun edit(profile: JsonObject, edit: ProfileEdit, platform: Platform = Platform.Mac) =
        ProfileEdits.apply(profile, edit, platform, ReferenceActionValidator)

    private fun ok(outcome: EditOutcome): EditOutcome.Ok {
        if (outcome is EditOutcome.Failed) fail(outcome.message)
        outcome as EditOutcome.Ok
        assertIs<ConfigResult.Ok>(validateProfileConfig(outcome.profile, ReferenceActionValidator))
        return outcome
    }

    private fun fails(outcome: EditOutcome, pattern: String) {
        assertIs<EditOutcome.Failed>(outcome)
        assertTrue(Regex(pattern).containsMatchIn(outcome.message), outcome.message)
    }

    // ---------------------------------------------------------------------------------------------

    @Test
    fun `slugify, uniqueId and fitText`() {
        assertEquals("visual-studio-code", slugify("Visual Studio Code", "app"))
        assertEquals("cafe-unicode", slugify("Café ünïcode!!", "app"))
        assertEquals("app", slugify("微信", "app"))
        assertEquals("app-x-3", uniqueId("app-x", setOf("app-x", "app-x-2")))
        assertEquals("app-y", uniqueId("app-y", setOf("app-x")))
        assertEquals("Short", fitText("Short", 24))
        val long = fitText("Microsoft Remote Desktop Connection", 24)
        assertEquals(24, long.length)
        assertTrue(long.endsWith("…"))
        val emoji = fitText("${"a".repeat(22)}😀😀", 24)
        assertFalse(Character.isHighSurrogate(emoji[emoji.length - 2]), emoji)
    }

    @Test
    fun `addApp adds a minimal openApp key in the requested slot, leaving everything else untouched`() {
        val out = ok(edit(base, ProfileEdit.AddApp("empty", safari, slot = 3)))
        assertEquals(
            listOf(json("""{"id":"app-safari","slot":3,"label":"Safari","action":{"mac":{"type":"openApp","app":"/Applications/Safari.app"}}}""")),
            out.keys(1),
        )
        assertEquals("app-safari", out.keyId)
        assertEquals(base, out.profile.withKeys(1) { emptyList() })
    }

    @Test
    fun `addApp uses the windows variant on Windows`() {
        val out = ok(edit(base, ProfileEdit.AddApp("empty", AppChoice("Spotify", "C:\\Start\\Spotify.lnk")), Platform.Windows))
        assertEquals(json("""{"windows":{"type":"openApp","app":"C:\\Start\\Spotify.lnk"}}"""), out.keys(1)[0]["action"])
    }

    @Test
    fun `addApp fills the first free slot and makes ids unique`() {
        val p = base.withKeys(1) { listOf(json("""{"id":"app-safari","slot":0,"label":"x","action":{"type":"openUrl","url":"https://x.example"}}""")) }
        val out = ok(edit(p, ProfileEdit.AddApp("empty", safari)))
        assertEquals(listOf("app-safari" to 0, "app-safari-2" to 1), out.keys(1).map { it.id() to it.slot() })
    }

    @Test
    fun `addApp refuses an occupied or out-of-grid slot`() {
        fails(edit(base, ProfileEdit.AddApp("main", safari, slot = 0)), "already taken")
        fails(edit(base, ProfileEdit.AddApp("main", safari, slot = 4)), "outside the grid")
        fails(edit(base, ProfileEdit.AddApp("nope", safari)), "no longer exists")
    }

    @Test
    fun `addApp creates an Apps page when the page is full`() {
        val out = ok(edit(full, ProfileEdit.AddApp("main", safari)))
        val page = out.pages()[2]
        assertEquals(3, out.pages().size)
        assertEquals(Triple("apps", "Apps", 0), Triple(page.id(), page.str("name"), out.keys(2)[0].slot()))
        assertEquals("apps", out.pageId)
    }

    @Test
    fun `addApp reports when every page is full and no page can be added`() {
        val pages = JsonArray(
            (0 until 20).map { i ->
                json(
                    """{"id":"p$i","name":"P$i","keys":[${(0..3).joinToString(",") { s -> """{"id":"k$i-$s","slot":$s,"label":"","action":{"type":"openUrl","url":"https://x.example"}}""" }}]}""",
                )
            },
        )
        fails(edit(JsonObject(full + ("pages" to pages)), ProfileEdit.AddApp("p0", safari)), "full.*at most 20 pages")
    }

    @Test
    fun `addApp shortens long names to the label limit`() {
        val out = ok(edit(base, ProfileEdit.AddApp("empty", AppChoice("A Really Very Long Application Name", "/Applications/Long.app"))))
        assertEquals(24, out.keys(1)[0].str("label")!!.length)
    }

    @Test
    fun `setApp replaces this platform's openApp, keeps the other platform, drops the image, relabels`() {
        val out = ok(edit(base, ProfileEdit.SetApp("notes", safari)))
        assertEquals(
            json("""{"id":"notes","slot":1,"label":"Safari","action":{"mac":{"type":"openApp","app":"/Applications/Safari.app"},"windows":{"type":"openApp","app":"notepad"}}}"""),
            out.keys(0)[1],
        )
    }

    @Test
    fun `setApp turns a plain openApp into a platform variant`() {
        val p = base.withKey(0, 1) { JsonObject(it + ("action" to json("""{"type":"openApp","app":"Notes"}"""))) }
        val out = ok(edit(p, ProfileEdit.SetApp("notes", safari)))
        assertEquals(json("""{"mac":{"type":"openApp","app":"/Applications/Safari.app"}}"""), out.keys(0)[1]["action"])
    }

    @Test
    fun `setApp turns another kind of key into an app key, keeping colours`() {
        val p = base.withKey(0, 0) { JsonObject(it + ("icon" to JsonPrimitive("play-pause"))) }
        val out = ok(edit(p, ProfileEdit.SetApp("play", safari)))
        assertEquals(
            json("""{"id":"play","slot":0,"label":"Safari","background":"#112233","x_key":"keep","action":{"mac":{"type":"openApp","app":"/Applications/Safari.app"}}}"""),
            out.keys(0)[0],
        )
        // An app only for the other platform is replaced as a whole.
        val q = base.withKey(0, 1) { JsonObject(it + ("action" to json("""{"windows":{"type":"openApp","app":"notepad"}}"""))) }
        val out2 = ok(edit(q, ProfileEdit.SetApp("notes", safari)))
        assertEquals(json("""{"mac":{"type":"openApp","app":"/Applications/Safari.app"}}"""), out2.keys(0)[1]["action"])
    }

    @Test
    fun `addKey adds the built key in the slot, leaving everything else untouched`() {
        val out = ok(edit(base, ProfileEdit.AddKey("empty", snipKey, slot = 2)))
        assertEquals(
            listOf(JsonObject(json("""{"id":"system-screenshot","slot":2,"label":"Screenshot","icon":"screenshot","image":null}""") + ("action" to snipKey.action!!))),
            out.keys(1),
        )
        assertEquals("system-screenshot", out.keyId)
        assertEquals("empty", out.pageId)
        assertEquals(base.pages()[0], out.pages()[0])
        assertEquals(json("""{"keep":true}"""), out.profile["x_custom"])
    }

    @Test
    fun `addKey makes ids unique across the whole profile`() {
        val a = ok(edit(base, ProfileEdit.AddKey("empty", muteKey)))
        val b = ok(edit(a.profile, ProfileEdit.AddKey("main", muteKey)))
        val c = ok(edit(b.profile, ProfileEdit.AddKey("empty", muteKey.copy(idBase = "play"))))
        assertEquals(listOf("sound-mute", "sound-mute-2", "play-2"), listOf(a.keyId, b.keyId, c.keyId))
        assertEquals("key", ok(edit(base, ProfileEdit.AddKey("empty", muteKey.copy(idBase = "bad id!")))).keyId)
    }

    @Test
    fun `addKey fills the first free slot and overflows to an Actions page`() {
        val a = ok(edit(base, ProfileEdit.AddKey("main", muteKey)))
        assertEquals(2, a.keys(0).last().slot())
        val b = ok(edit(full, ProfileEdit.AddKey("main", muteKey)))
        assertEquals(3, b.pages().size)
        assertEquals("actions" to "Actions", b.pages()[2].id() to b.pages()[2].str("name"))
        assertEquals("actions", b.pageId)
        val c = ok(edit(b.profile, ProfileEdit.AddKey("main", muteKey)))
        assertEquals("actions", c.pageId)
        assertEquals(3, c.pages().size)
        assertEquals(listOf("sound-mute" to 0, "sound-mute-2" to 1), c.keys(2).map { it.id() to it.slot() })
        fails(edit(base, ProfileEdit.AddKey("main", muteKey, slot = 0)), "already taken")
        fails(edit(base, ProfileEdit.AddKey("main", muteKey, slot = 4)), "outside the grid")
        fails(edit(base, ProfileEdit.AddKey("gone", muteKey)), "no longer exists")
    }

    @Test
    fun `addKey shortens the label and re-validates the action`() {
        val out = ok(edit(base, ProfileEdit.AddKey("empty", muteKey.copy(label = "A very long label for a mute key"))))
        assertEquals("A very long label for a…", out.keys(1)[0].str("label"))
        fails(edit(base, ProfileEdit.AddKey("empty", muteKey.copy(action = json("""{"type":"openUrl","url":"file:///etc"}""")))), "invalid")
    }

    @Test
    fun `replaceAction replaces action, label and icon, keeping id, slot, colours and unknown fields`() {
        val out = ok(edit(base, ProfileEdit.ReplaceAction("play", muteKey)))
        assertEquals(json("""{"id":"play","slot":0,"label":"Mute","background":"#112233","x_key":"keep","icon":"mute","action":{"type":"media","command":"mute"}}"""), out.keys(0)[0])
        val app = ok(edit(base, ProfileEdit.ReplaceAction("notes", muteKey)))
        assertEquals(json("""{"id":"notes","slot":1,"label":"Mute","icon":"mute","action":{"type":"media","command":"mute"}}"""), app.keys(0)[1])
        fails(edit(base, ProfileEdit.ReplaceAction("nope", muteKey)), "no longer exists")
    }

    @Test
    fun `setIcon sets a named icon on a plain key`() {
        val out = ok(edit(base, ProfileEdit.SetIcon("play", "star")))
        assertEquals(JsonObject(base.keysAt(0)[0] + ("icon" to JsonPrimitive("star"))), out.keys(0)[0])
    }

    @Test
    fun `setIcon hides a picture so the icon shows, automatic brings it back`() {
        val plainApp = json("""{"id":"notes","slot":1,"label":"Notes","action":{"mac":{"type":"openApp","app":"Notes"}}}""")
        val p = base.withKey(0, 1) { plainApp }
        val set = ok(edit(p, ProfileEdit.SetIcon("notes", "mail")))
        assertEquals("mail", set.keys(0)[1].str("icon"))
        assertEquals(JsonNull, set.keys(0)[1]["image"])
        val auto = ok(edit(set.profile, ProfileEdit.SetIcon("notes", null)))
        assertEquals(plainApp, auto.keys(0)[1])
        val file = ok(edit(base, ProfileEdit.SetIcon("notes", "file")))
        assertEquals(JsonNull, file.keys(0)[1]["image"])
    }

    @Test
    fun `setIcon automatic removes only the icon, unknown names and keys are refused`() {
        val p = base.withKey(0, 0) { JsonObject(it + ("icon" to JsonPrimitive("star"))) }
        assertEquals(base.keysAt(0)[0], ok(edit(p, ProfileEdit.SetIcon("play", null))).keys(0)[0])
        fails(edit(base, ProfileEdit.SetIcon("play", "rocket")), "not in the list")
        fails(edit(base, ProfileEdit.SetIcon("nope", "star")), "no longer exists")
    }

    @Test
    fun `moveKey into an empty slot and swaps on the same page`() {
        val moved = ok(edit(base, ProfileEdit.MoveKey("play", "main", 3)))
        assertEquals(listOf("play" to 3, "notes" to 1), moved.keys(0).map { it.id() to it.slot() })
        val swapped = ok(edit(base, ProfileEdit.MoveKey("play", "main", 1)))
        assertEquals(listOf("play" to 1, "notes" to 0), swapped.keys(0).map { it.id() to it.slot() })
    }

    @Test
    fun `moveKey to another page, requested slot or the first free one`() {
        val a = ok(edit(base, ProfileEdit.MoveKey("notes", "empty", 2)))
        assertEquals(listOf("play"), a.keys(0).map { it.id() })
        assertEquals(listOf("notes" to 2), a.keys(1).map { it.id() to it.slot() })
        assertEquals("app:Notes", a.keys(1)[0].str("image"), "fields travel with the key")
        assertEquals(0, ok(edit(base, ProfileEdit.MoveKey("notes", "empty"))).keys(1)[0].slot())
    }

    @Test
    fun `moveKey swaps across pages`() {
        val p = base.withKeys(1) { listOf(json("""{"id":"other","slot":0,"label":"O","action":{"type":"openUrl","url":"https://o.example"}}""")) }
        val out = ok(edit(p, ProfileEdit.MoveKey("notes", "empty", 0)))
        assertEquals(listOf("play" to 0, "other" to 1), out.keys(0).map { it.id() to it.slot() })
        assertEquals(listOf("notes" to 0), out.keys(1).map { it.id() to it.slot() })
    }

    @Test
    fun `moveKey refuses a full target page and is a no-op onto itself`() {
        val moved = full.withKeys(1) { listOf(json("""{"id":"lonely","slot":0,"label":"L","action":{"type":"openUrl","url":"https://l.example"}}""")) }
        fails(edit(moved, ProfileEdit.MoveKey("lonely", "main")), "“Main” is full")
        assertEquals(base, ok(edit(base, ProfileEdit.MoveKey("play", "main", 0))).profile)
    }

    @Test
    fun `moveKey refuses unknown keys, pages and out-of-grid slots`() {
        fails(edit(base, ProfileEdit.MoveKey("nope", "main")), "no longer exists")
        fails(edit(base, ProfileEdit.MoveKey("play", "nope")), "no longer exists")
        fails(edit(base, ProfileEdit.MoveKey("play", "main", 9)), "outside the grid")
    }

    @Test
    fun `removeKey removes a key and nothing else`() {
        assertEquals(base.withKeys(0) { it.drop(1) }, ok(edit(base, ProfileEdit.RemoveKey("play"))).profile)
        fails(edit(base, ProfileEdit.RemoveKey("nope")), "no longer exists")
    }

    @Test
    fun `renameKey trims, may be empty, keeps the rest`() {
        val out = ok(edit(base, ProfileEdit.RenameKey("play", "  Go  ")))
        assertEquals(JsonObject(base.keysAt(0)[0] + ("label" to JsonPrimitive("Go"))), out.keys(0)[0])
        ok(edit(base, ProfileEdit.RenameKey("play", "")))
        fails(edit(base, ProfileEdit.RenameKey("play", "x".repeat(25))), "at most 24")
    }

    @Test
    fun `addPage gets a unique id`() {
        val out = ok(edit(base, ProfileEdit.AddPage(" Main ")))
        assertEquals(json("""{"id":"main-2","name":"Main","keys":[]}"""), out.pages()[2])
        assertEquals("main-2", out.pageId)
        fails(edit(base, ProfileEdit.AddPage("   ")), "1–32")
        fails(edit(base, ProfileEdit.AddPage("x".repeat(33))), "1–32")
    }

    @Test
    fun `renamePage keeps its id and keys`() {
        val out = ok(edit(base, ProfileEdit.RenamePage("main", "Stream")))
        assertEquals(JsonObject(base.pages()[0] + ("name" to JsonPrimitive("Stream"))), out.pages()[0])
        fails(edit(base, ProfileEdit.RenamePage("nope", "X")), "no longer exists")
    }

    @Test
    fun `removePage deletes only empty pages, never the last one`() {
        assertEquals(listOf("main"), ok(edit(base, ProfileEdit.RemovePage("empty"))).pages().map { it.id() })
        fails(edit(base, ProfileEdit.RemovePage("main")), "Only empty pages")
        val single = JsonObject(base + ("pages" to JsonArray(listOf(json("""{"id":"only","name":"Only","keys":[]}""")))))
        fails(edit(single, ProfileEdit.RemovePage("only")), "at least one page")
    }

    @Test
    fun `removePage drops follow-app entries pointing at it`() {
        val p = JsonObject(base + ("followApps" to json("""{"apps":[{"match":"Safari","page":"empty"},{"match":"Notes","page":"main"}],"defaultPage":"empty","x":1}""")))
        val out = ok(edit(p, ProfileEdit.RemovePage("empty")))
        assertEquals(json("""{"apps":[{"match":"Notes","page":"main"}],"x":1}"""), out.profile["followApps"])
    }

    @Test
    fun `editing an invalid profile is refused`() {
        fails(edit(json("""{"name":"x"}"""), ProfileEdit.AddPage("P")), "has errors")
    }

    @Test
    fun `setKeyStyle sets and clears colours and the glyph`() {
        val out = ok(edit(base, ProfileEdit.SetKeyStyle("notes", background = "#0A0B0C", glyph = "★")))
        assertEquals("#0A0B0C", out.keys(0)[1].str("background"))
        assertEquals("★", out.keys(0)[1].str("glyph"))
        val cleared = ok(edit(base, ProfileEdit.SetKeyStyle("play", background = KeyStyle.CLEAR, glyph = KeyStyle.CLEAR)))
        assertFalse("background" in cleared.keys(0)[0])
        assertFalse("glyph" in cleared.keys(0)[0])
        assertEquals("keep", cleared.keys(0)[0].str("x_key"))
        fails(edit(base, ProfileEdit.SetKeyStyle("play", foreground = "red")), "#RRGGBB")
        fails(edit(base, ProfileEdit.SetKeyStyle("play", glyph = "toolong")), "1–4")
    }

    @Test
    fun `setGestureAction merges this platform into a variant and refuses folder keys`() {
        val hold = json("""{"type":"media","command":"next"}""")
        val out = ok(edit(base, ProfileEdit.SetGestureAction("play", KeyGesture.Hold, hold)))
        assertEquals(hold, out.keys(0)[0]["holdAction"])
        // A plain action replaces only this platform's side of a variant tap action.
        val tap = ok(edit(base, ProfileEdit.SetGestureAction("notes", KeyGesture.Tap, hold, label = " Next ")))
        assertEquals(json("""{"mac":{"type":"media","command":"next"},"windows":{"type":"openApp","app":"notepad"}}"""), tap.keys(0)[1]["action"])
        assertEquals("Next", tap.keys(0)[1].str("label"))
        val cleared = ok(edit(out.profile, ProfileEdit.ClearGestureAction("play", KeyGesture.Hold)))
        assertEquals(base, cleared.profile)
        fails(edit(base, ProfileEdit.ClearGestureAction("play", KeyGesture.Tap)), "hold and double-tap")
        val folder = ok(edit(base, ProfileEdit.AddFolder("main", "Tools")))
        fails(edit(folder.profile, ProfileEdit.SetGestureAction(folder.keyId!!, KeyGesture.Hold, hold)), "Folder and back keys")
    }

    @Test
    fun `addFolder adds a folder key and a hidden page with a Back key right after its parent`() {
        val out = ok(edit(base, ProfileEdit.AddFolder("main", "  My   Tools ")))
        assertEquals(listOf("main", "my-tools", "empty"), out.pages().map { it.id() })
        assertEquals(json("""{"id":"folder-my-tools","slot":2,"label":"My Tools","folder":"my-tools"}"""), out.keys(0)[2])
        assertEquals(json("""{"id":"my-tools","name":"My Tools","hidden":true,"keys":[{"id":"my-tools-back","slot":0,"label":"Back","back":true}]}"""), out.pages()[1])
        assertEquals("my-tools" to "folder-my-tools", out.pageId to out.keyId)
        fails(edit(full, ProfileEdit.AddFolder("main", "X")), "is full")
        fails(edit(base, ProfileEdit.AddFolder("main", "X", slot = 0)), "already taken")
        fails(edit(base, ProfileEdit.AddFolder("main", " ")), "1–32")
    }

    @Test
    fun `removeFolder removes the key and its page only when the page holds nothing but Back keys`() {
        val added = ok(edit(base, ProfileEdit.AddFolder("main", "Tools")))
        val removed = ok(edit(added.profile, ProfileEdit.RemoveFolder(added.keyId!!)))
        assertEquals(base, removed.profile)
        val busy = ok(edit(added.profile, ProfileEdit.AddKey("tools", muteKey)))
        fails(edit(busy.profile, ProfileEdit.RemoveFolder(added.keyId!!)), "still has keys")
        fails(edit(base, ProfileEdit.RemoveFolder("play")), "not a folder")
    }

    // ---------------------------------------------------------------------------------------------

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text.trimIndent()) as JsonObject

    private fun JsonObject.pages(): List<JsonObject> = getValue("pages").jsonArray.map { it.jsonObject }

    private fun JsonObject.keysAt(page: Int): List<JsonObject> = pages()[page].getValue("keys").jsonArray.map { it.jsonObject }

    private fun EditOutcome.Ok.pages() = profile.pages()

    private fun EditOutcome.Ok.keys(page: Int) = profile.keysAt(page)

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.id(): String? = str("id")

    private fun JsonObject.slot(): Int? = this["slot"]?.jsonPrimitive?.content?.toInt()

    private fun JsonObject.withKeys(page: Int, change: (List<JsonObject>) -> List<JsonElement>): JsonObject {
        val pages = pages().toMutableList()
        pages[page] = JsonObject(pages[page] + ("keys" to JsonArray(change(keysAt(page)))))
        return JsonObject(this + ("pages" to JsonArray(pages)))
    }

    private fun JsonObject.withKey(page: Int, index: Int, change: (JsonObject) -> JsonObject): JsonObject =
        withKeys(page) { keys -> keys.mapIndexed { i, key -> if (i == index) change(key) else key } }
}
