package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ConfigPage
import dev.youdroid.mobideck.desktop.server.deck.ICON_NAMES
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.editor.AppChoice
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeckEditorPresenterTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    /** The deck of app/folders.test.ts. */
    private val deck = ProfileConfig(
        name = "T",
        columns = 3,
        rows = 2,
        pages = listOf(
            ConfigPage("main", "Main", listOf(ConfigKey("f", 0, "Tools", folder = "tools"))),
            ConfigPage("tools", "Tools", listOf(ConfigKey("b", 0, "Back", back = true), ConfigKey("g", 1, "Git", folder = "git")), hidden = true),
            ConfigPage("git", "Git", emptyList(), hidden = true),
            ConfigPage("loop", "Loop", listOf(ConfigKey("self", 0, "Loop", folder = "loop")), hidden = true),
        ),
    )

    // ---- folders.test.ts ----

    @Test
    fun `finds the key that opens a folder`() {
        assertEquals("g", folderKeyFor(deck, "git")?.second?.id)
        assertEquals("tools", folderKeyFor(deck, "git")?.first?.id)
        assertNull(folderKeyFor(deck, "main"))
    }

    @Test
    fun `builds the breadcrumb through nested folders and survives cycles`() {
        assertEquals(listOf("Main", "Tools", "Git"), folderPath(deck, "git"))
        assertEquals(listOf("Main"), folderPath(deck, "main"))
        assertEquals(listOf("Loop"), folderPath(deck, "loop"))
    }

    @Test
    fun `describes navigation keys`() {
        assertTrue(navigationKind(deck.pages[0].keys[0])!!.contains("folder"))
        assertTrue(navigationKind(deck.pages[1].keys[0])!!.contains("Leaves"))
        assertNull(navigationKind(ConfigKey("x", 0, "x")))
    }

    // ---- Kotlin-only navigation ----

    @Test
    fun `a folder leads back to its parent and belongs to its root tab`() {
        assertEquals("tools", parentPageOf(deck, "git"))
        assertEquals("main", parentPageOf(deck, "tools"))
        assertNull(parentPageOf(deck, "main"))
        assertEquals("main", rootPageOf(deck, "git"))
        assertEquals("main", rootPageOf(deck, "main"))
        assertNull(rootPageOf(deck, "loop"), "a folder only it opens has no root")
        assertNull(rootPageOf(deck, "nope"))
    }

    @Test
    fun `page tabs list visible pages first`() {
        assertEquals(listOf("main", "tools", "git", "loop"), pageTabs(deck).map { it.id })
        val mixed = deck.copy(pages = listOf(deck.pages[1], deck.pages[0]))
        assertEquals(listOf("main", "tools"), pageTabs(mixed).map { it.id })
    }

    // ---- toolbar (renderer.ts renderDeck / folders.ts renderFolderAndFollow) ----

    @Test
    fun `only empty pages and empty folders can be deleted, never the last page`() {
        val main = pageToolbar(deck, "main")
        assertEquals("1 of 6 keys · 3 × 2", main.info)
        assertFalse(main.isFolder)
        assertFalse(main.canDeletePage)
        assertEquals("Only empty pages can be deleted.", main.deleteHint)

        val tools = pageToolbar(deck, "tools")
        assertTrue(tools.isFolder)
        assertEquals("f", tools.folderKeyId)
        assertFalse(tools.canDeletePage, "Git is still in it")

        val git = pageToolbar(deck, "git")
        assertTrue(git.canDeletePage)
        assertNull(git.deleteHint)

        val orphan = pageToolbar(deck.copy(pages = deck.pages + ConfigPage("lost", "Lost", emptyList(), hidden = true)), "lost")
        assertFalse(orphan.canDeletePage)

        val single = deck.copy(pages = listOf(ConfigPage("only", "Only", emptyList())))
        assertEquals("A deck needs at least one page.", pageToolbar(single, "only").deleteHint)
        val two = deck.copy(pages = listOf(ConfigPage("a", "A", emptyList()), ConfigPage("b", "B", emptyList())))
        assertTrue(pageToolbar(two, "b").canDeletePage)
    }

    @Test
    fun `no page or folder can be added at the page limit`() {
        val full = deck.copy(pages = (1..20).map { ConfigPage("p$it", "P$it", emptyList()) })
        val toolbar = pageToolbar(full, "p1")
        assertFalse(toolbar.canAddPage)
        assertFalse(toolbar.canAddFolder)
        assertTrue(pageToolbar(deck, "main").canAddFolder)
    }

    // ---- grid ----

    @Test
    fun `cells carry the key's picture and its gesture marks`() {
        val multi = json("""{ "type": "multi", "actions": [ { "type": "media", "command": "mute" }, { "type": "delay", "ms": 100 }, { "type": "media", "command": "next" } ] }""")
        val tap = json("""{ "type": "media", "command": "mute" }""")
        val config = deck.copy(
            pages = listOf(
                ConfigPage(
                    "main", "Main",
                    listOf(
                        ConfigKey("m", 0, "Multi", action = multi, holdAction = tap, doubleAction = tap),
                        ConfigKey("p", 1, "Plain", action = tap),
                    ),
                ),
            ),
        )
        val picture = dev.youdroid.mobideck.desktop.server.images.KeyImage("file:/x.png", byteArrayOf(1), 1, 1)
        val cells = keyCells(config, "main", Platform.Mac) { if (it.id == "p") picture else null }
        assertEquals(6, cells.size)
        assertEquals("3× H 2×", cells[0].marks)
        assertNull(cells[1].marks)
        assertEquals(picture, cells[1].image)
        assertEquals(emptyList(), keyCells(config, "nope", Platform.Mac))
    }

    @Test
    fun `step counts follow this computer's side of a platform variant`() {
        val variant = json("""{ "mac": { "type": "multi", "actions": [ {"type":"media","command":"mute"}, {"type":"media","command":"next"} ] }, "windows": { "type": "media", "command": "mute" } }""")
        assertEquals(2, stepCount(variant, Platform.Mac))
        assertNull(stepCount(variant, Platform.Windows))
        assertNull(stepCount(variant, Platform.Unsupported))
        assertNull(stepCount(null, Platform.Mac))
    }

    // ---- drag and drop ----

    @Test
    fun `a drop moves to the slot, into a folder, or nowhere`() {
        val empty = KeyCell(4)
        val other = KeyCell(2, "x", "X")
        val folder = KeyCell(0, "f", "Tools", folder = "tools")
        val self = KeyCell(1, "k", "K")
        assertEquals(ProfileEdit.MoveKey("k", "main", 4), dropEdit("k", DropTarget("main", empty)))
        assertEquals(ProfileEdit.MoveKey("k", "main", 2), dropEdit("k", DropTarget("main", other)))
        assertEquals(ProfileEdit.MoveKey("k", "tools"), dropEdit("k", DropTarget("main", folder)))
        assertNull(dropEdit("k", DropTarget("main", self)))
        assertEquals(ProfileEdit.MoveKey("f", "main", 1), dropEdit("f", DropTarget("main", self)), "a folder key moves like any key")
    }

    @Test
    fun `slotAt maps a point to its cell, gaps included`() {
        // 3 × 2 cells of 100 with gaps of 10.
        assertEquals(0, slotAt(0f, 0f, 3, 2, 100f, 10f))
        assertEquals(0, slotAt(105f, 50f, 3, 2, 100f, 10f), "the gap belongs to the cell before it")
        assertEquals(1, slotAt(110f, 50f, 3, 2, 100f, 10f))
        assertEquals(5, slotAt(329f, 209f, 3, 2, 100f, 10f))
        assertNull(slotAt(331f, 50f, 3, 2, 100f, 10f))
        assertNull(slotAt(50f, 221f, 3, 2, 100f, 10f))
        assertNull(slotAt(-1f, 50f, 3, 2, 100f, 10f))
        assertNull(slotAt(1f, 1f, 3, 2, 0f, 10f))
    }

    // ---- picker seam ----

    @Test
    fun `picked results become the matching edit`() {
        val key = NewKey("media-play-pause", "Play/Pause", action = json("""{ "type": "media", "command": "playPause" }"""))
        val app = AppChoice("Safari", "/Applications/Safari.app")
        val action = json("""{ "type": "media", "command": "mute" }""")
        val add = ActionPickTarget.AddKey("main", 3)
        assertEquals(ProfileEdit.AddKey("main", key, 3), pickEdit(add, PickResult.Key(key)))
        assertEquals(ProfileEdit.AddApp("main", app, 3), pickEdit(add, PickResult.App(app)))
        assertEquals(
            ProfileEdit.AddKey("main", NewKey("multi-morning", "Morning", action = action), 3),
            pickEdit(add, PickResult.Action(action, " Morning ")),
        )
        assertEquals("Steps", (pickEdit(add, PickResult.Action(action)) as ProfileEdit.AddKey).key.label)

        val tap = ActionPickTarget.KeyAction("k", KeyGesture.Tap)
        assertEquals(ProfileEdit.ReplaceAction("k", key), pickEdit(tap, PickResult.Key(key)))
        assertEquals(ProfileEdit.SetApp("k", app), pickEdit(tap, PickResult.App(app)))
        assertEquals(ProfileEdit.SetGestureAction("k", KeyGesture.Tap, action, "L"), pickEdit(tap, PickResult.Action(action, "L")))

        val hold = ActionPickTarget.KeyAction("k", KeyGesture.Hold)
        assertEquals(ProfileEdit.SetGestureAction("k", KeyGesture.Hold, key.action!!), pickEdit(hold, PickResult.Key(key)))
        assertNull(pickEdit(hold, PickResult.Key(key.copy(action = null))), "a toggle key has no action to run on hold")
        assertNull(pickEdit(hold, PickResult.App(app)))
        assertEquals(ProfileEdit.SetGestureAction("k", KeyGesture.Double, action), pickEdit(ActionPickTarget.KeyAction("k", KeyGesture.Double), PickResult.Action(action)))
    }

    @Test
    fun `picker titles name the slot or key`() {
        assertEquals("Add to key 1", pickerTitle(ActionPickTarget.AddKey("main", 0), null))
        assertEquals("Add a key", pickerTitle(ActionPickTarget.AddKey("main"), null))
        assertEquals("Change “Mute”", pickerTitle(ActionPickTarget.KeyAction("k", KeyGesture.Tap), "Mute"))
        assertEquals("Hold this key", pickerTitle(ActionPickTarget.KeyAction("k", KeyGesture.Hold), " "))
        assertEquals("Double-tap “Mute”", pickerTitle(ActionPickTarget.KeyAction("k", KeyGesture.Double), "Mute"))
    }

    @Test
    fun `apps filter by name, ignoring case`() {
        val apps = listOf(InstalledApp("Safari", "/A/Safari.app"), InstalledApp("Slack", "/A/Slack.app"))
        assertEquals(apps, filterApps(apps, " "))
        assertEquals(listOf("Slack"), filterApps(apps, "SLA").map { it.name })
    }

    // ---- icons and colours ----

    @Test
    fun `icon choices are the protocol names matching the query`() {
        assertEquals(ICON_NAMES, iconChoices(""))
        assertEquals(listOf("mic", "mic-off"), iconChoices(" MIC "))
        assertEquals(emptyList(), iconChoices("rocket"))
    }

    @Test
    fun `colours normalise to #RRGGBB`() {
        assertEquals("#1E3A5F", normaliseColour(" 1e3a5f "))
        assertEquals("#ABCDEF", normaliseColour("#abcdef"))
        assertNull(normaliseColour("#abc"))
        assertNull(normaliseColour("#ghijkl"))
        assertTrue(KEY_COLOURS.all { normaliseColour(it) == it })
        assertEquals(KEY_COLOURS.size, KEY_COLOURS.toSet().size)
    }

    @Test
    fun `opensApp sees an openApp action, also inside a platform variant`() {
        val open = kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("openApp")) }
        val url = kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("openUrl")) }
        kotlin.test.assertTrue(opensApp(open))
        kotlin.test.assertTrue(opensApp(kotlinx.serialization.json.buildJsonObject { put("mac", open); put("windows", url) }))
        kotlin.test.assertFalse(opensApp(url))
        kotlin.test.assertFalse(opensApp(null))
    }
}
