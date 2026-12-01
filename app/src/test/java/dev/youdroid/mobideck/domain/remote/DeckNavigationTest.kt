package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckNavigationTest {

    private fun key(id: String, slot: Int, folder: String? = null, back: Boolean = false) =
        RemoteKey(id, slot, id, glyph = null, backgroundRgb = null, foregroundRgb = null, folderPageId = folder, isBack = back)

    private fun page(id: String, hidden: Boolean = false, vararg keys: RemoteKey) = RemotePage(id, id.replaceFirstChar(Char::uppercase), keys.toList(), hidden)

    /** main, browser (visible); tools ⊃ git (folders); loop opens itself; bare has no back key. */
    private val profile = RemoteProfile(
        name = "P",
        columns = 3,
        rows = 2,
        pages = listOf(
            page("main", false, key("to-tools", 0, folder = "tools"), key("to-browser", 1, folder = "browser"), key("plain", 2)),
            page("tools", true, key("tools-back", 0, back = true), key("to-git", 1, folder = "git")),
            page("browser", false),
            page("git", true, key("git-back", 0, back = true), key("to-loop", 1, folder = "loop")),
            page("loop", true, key("loop-self", 0, folder = "loop")),
            page("bare", true, key("x", 3)),
        ),
    )

    private val home = DeckLocation()

    @Test
    fun `visible pages skip folders`() {
        assertEquals(listOf("main", "browser"), profile.visiblePages.map { it.id })
    }

    @Test
    fun `opening folders pushes, back pops, and back on a normal page is a no-op`() {
        val tools = DeckNavigation.openFolder(profile, home, "tools")
        assertEquals(listOf("tools"), tools.folderStack)
        val git = DeckNavigation.openFolder(profile, tools, "git")
        assertEquals(listOf("tools", "git"), git.folderStack)
        assertEquals("git", DeckNavigation.currentFolder(profile, git)?.id)
        assertEquals(tools, DeckNavigation.back(git))
        assertEquals(home, DeckNavigation.back(DeckNavigation.back(git)))
        assertSame(home, DeckNavigation.back(home))
        assertNull(DeckNavigation.currentFolder(profile, home))
    }

    @Test
    fun `unknown folders are ignored and a visible target just shows that page`() {
        assertSame(home, DeckNavigation.openFolder(profile, home, "nope"))
        val inFolder = DeckLocation(0, listOf("tools"))
        assertEquals(DeckLocation(1, emptyList()), DeckNavigation.openFolder(profile, inFolder, "browser"))
    }

    @Test
    fun `a folder already open unwinds instead of looping, and depth stops at 8`() {
        val deep = DeckLocation(0, listOf("tools", "git", "loop"))
        assertEquals(deep, DeckNavigation.openFolder(profile, deep, "loop"))
        assertEquals(listOf("tools"), DeckNavigation.openFolder(profile, deep, "tools").folderStack)

        val many = (1..9).map { RemotePage("f$it", "F$it", listOf(key("k$it", 0, folder = "f${it + 1}")), hidden = true) }
        val nested = profile.copy(pages = profile.pages + many)
        var location = home
        for (i in 1..9) location = DeckNavigation.openFolder(nested, location, "f$i")
        assertEquals(FolderRules.MAX_DEPTH, location.folderStack.size)
        assertEquals("f8", location.folderStack.last())
    }

    @Test
    fun `navigate handles folder and back keys and leaves every other key alone`() {
        val opened = DeckNavigation.navigate(profile, home, "to-tools")
        assertEquals(listOf("tools"), opened?.folderStack)
        assertEquals(home, DeckNavigation.navigate(profile, opened!!, "tools-back"))
        assertEquals(home, DeckNavigation.navigate(profile, opened, DeckNavigation.SYNTHETIC_BACK_KEY_ID))
        assertNull(DeckNavigation.navigate(profile, home, "plain"))
        assertNull(DeckNavigation.navigate(profile, home, "strip:volume"))
    }

    @Test
    fun `follow hints jump, clear folders, open hidden targets, and respect the user`() {
        val inFolder = DeckLocation(0, listOf("tools", "git"))
        assertEquals(DeckLocation(1, emptyList()), DeckNavigation.followHint(profile, inFolder, "browser", followEnabled = true, keyHeld = false))
        assertEquals(DeckLocation(0, listOf("git")), DeckNavigation.followHint(profile, inFolder, "git", followEnabled = true, keyHeld = false))
        assertNull(DeckNavigation.followHint(profile, inFolder, "browser", followEnabled = false, keyHeld = false))
        assertNull(DeckNavigation.followHint(profile, inFolder, "browser", followEnabled = true, keyHeld = true))
        assertNull(DeckNavigation.followHint(profile, inFolder, "nope", followEnabled = true, keyHeld = false))
    }

    @Test
    fun `sanitize drops folders the layout no longer has`() {
        assertEquals(listOf("tools"), DeckNavigation.sanitize(profile, listOf("tools", "gone", "git")))
        assertEquals(emptyList<String>(), DeckNavigation.sanitize(profile, listOf("main")))
        assertEquals(FolderRules.MAX_DEPTH, DeckNavigation.sanitize(profile, List(12) { "tools" }).size)
    }

    @Test
    fun `breadcrumb starts at the swipe page the folders were opened from`() {
        assertEquals(listOf("Browser", "Tools", "Git"), DeckNavigation.breadcrumb(profile, DeckLocation(1, listOf("tools", "git"))))
        assertEquals(listOf("Main"), DeckNavigation.breadcrumb(profile, home))
    }

    @Test
    fun `a folder without a back key gets one in slot 0 when that slot is free`() {
        val bare = profile.pageById("bare")!!
        val drawn = DeckNavigation.withWayOut(bare, "Back")
        val back = drawn.keyAt(0)!!
        assertTrue(back.isBack && back.isNavigation)
        assertEquals("Back", back.label)
        assertEquals("back", back.iconName)
        assertEquals(DeckNavigation.SYNTHETIC_BACK_KEY_ID, back.id)
        val tools = profile.pageById("tools")!!
        assertSame(tools, DeckNavigation.withWayOut(tools, "Back"))
        val loop = profile.pageById("loop")!! // slot 0 taken (no back key): the folder bar is the way out
        assertSame(loop, DeckNavigation.withWayOut(loop, "Back"))
    }
}
