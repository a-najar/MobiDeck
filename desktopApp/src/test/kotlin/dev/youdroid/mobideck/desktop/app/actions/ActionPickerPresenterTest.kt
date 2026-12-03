package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.catalog.ActionForm
import dev.youdroid.mobideck.desktop.server.catalog.PickedPath
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActionPickerPresenterTest {
    private val mac = ReferenceActionCatalog().view(Platform.Mac)
    private fun entry(id: String) = mac.categories.flatMap { it.entries }.first { it.id == id }

    @Test
    fun `titles and submit labels follow the target`() {
        assertEquals("Add a key", ActionPickerPresenter.title(PickTarget.AddKey("p")))
        assertEquals("Change “Docs”", ActionPickerPresenter.title(PickTarget.Change("k", "Docs")))
        assertEquals("Double-tap on “Docs”", ActionPickerPresenter.title(PickTarget.Gesture("k", "Docs", KeyGesture.Double)))
        assertEquals("Add a step", ActionPickerPresenter.title(PickTarget.Step))
        assertEquals("Save", ActionPickerPresenter.submitLabel(PickTarget.Change("k", "Docs")))
        assertEquals("Add", ActionPickerPresenter.submitLabel(PickTarget.Step))
    }

    @Test
    fun `groups filter by name, hint or category and add sequences only for new keys`() {
        val all = ActionPickerPresenter.groups(mac, "", PickTarget.AddKey("p"))
        assertEquals("Sequences", all.last().id)
        assertTrue(all.first { it.id == "Advanced" }.warning!!.contains("full permissions"))
        assertTrue(ActionPickerPresenter.groups(mac, "", PickTarget.Step).none { it.id == "Sequences" })

        val media = ActionPickerPresenter.groups(mac, "media", PickTarget.Step)
        assertTrue(media.isNotEmpty())
        val play = ActionPickerPresenter.groups(mac, "PLAY/PAUSE", PickTarget.Step).flatMap { it.entries }.map { it.id }
        assertTrue("play-pause" in play)
        assertTrue(ActionPickerPresenter.groups(mac, "zzzz", PickTarget.AddKey("p")).isEmpty())
        assertEquals(listOf("Sequences"), ActionPickerPresenter.groups(mac, "steps", PickTarget.AddKey("p")).map { it.id }.filter { it == "Sequences" })
    }

    @Test
    fun `unavailable rows say why`() {
        val windows = ReferenceActionCatalog().view(Platform.Windows)
        val unavailable = windows.categories.flatMap { it.entries }.first { !it.available }
        assertEquals("Not available on Windows", ActionPickerPresenter.hintFor(unavailable, Platform.Windows))
    }

    @Test
    fun `suggested labels`() {
        val p = Platform.Mac
        assertEquals("⌘C", ActionPickerPresenter.suggestLabel(ActionFormUi(entry("shortcut"), keys = listOf("cmd", "c")), p))
        assertEquals("Hello", ActionPickerPresenter.suggestLabel(ActionFormUi(entry("type-text"), text = "  Hello\nworld"), p))
        assertEquals("github.com", ActionPickerPresenter.suggestLabel(ActionFormUi(entry("open-website"), url = "https://www.github.com/x"), p))
        assertEquals("Notes", ActionPickerPresenter.suggestLabel(ActionFormUi(entry("open-path"), picked = PickedPath("/Applications/Notes.app", true)), p))
        assertEquals("obs-cli", ActionPickerPresenter.suggestLabel(ActionFormUi(entry("shell-command"), command = "/usr/local/bin/obs-cli scene 1"), p))
        assertEquals(entry("type-text").defaultLabel, ActionPickerPresenter.suggestLabel(ActionFormUi(entry("type-text")), p))
        assertEquals(10, ActionPickerPresenter.fitLabel("a very long label indeed", 10).length)
    }

    @Test
    fun `quick checks before the catalogue`() {
        assertEquals("Enter the text to type.", ActionPickerPresenter.missing(ActionFormUi(entry("type-text"), text = "  ")))
        assertEquals("Enter a web address.", ActionPickerPresenter.missing(ActionFormUi(entry("open-website"))))
        assertEquals("Enter a command.", ActionPickerPresenter.missing(ActionFormUi(entry("shell-command"))))
        assertTrue(ActionPickerPresenter.missing(ActionFormUi(entry("snippet")))!!.contains("no snippets"))
        assertEquals(
            "Choose a snippet.",
            ActionPickerPresenter.missing(ActionFormUi(entry("snippet"), snippets = listOf(SnippetChoice("sig", "Signature")))),
        )
        assertNull(ActionPickerPresenter.missing(ActionFormUi(entry("play-pause"))))
        assertEquals(ActionForm.Media, entry("play-pause").form)
    }

    @Test
    fun `apps filter and status`() {
        val apps = listOf(InstalledApp("Safari", "/a"), InstalledApp("Slack", "/b"))
        assertEquals(listOf("Slack"), ActionPickerPresenter.filterApps(apps, " sla ").map { it.name })
        assertEquals("Looking for apps…", ActionPickerPresenter.appsStatus(null, 0))
        assertEquals("1 app", ActionPickerPresenter.appsStatus(apps, 1))
    }
}
