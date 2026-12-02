package dev.youdroid.mobideck.desktop.server.actions

import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

// Port of desktop-companion/src/actions/prepare.test.ts and snippets/expand.test.ts.
class ActionPreparerTest {
    private val now = LocalDateTime.of(2026, 1, 2, 3, 4)
    private val snippets = listOf(
        SnippetTemplate("sig", "Signature", "Thanks, {date}"),
        SnippetTemplate("quote", "Quote", "> {clipboard}"),
    )

    private class FakeHistory(private val items: List<String>, override val enabled: Boolean = true) : ClipboardHistoryView {
        override fun item(index: Int): String? = if (enabled) items.getOrNull(index) else null

        override suspend fun readCurrent(): String = "from-history-reader"
    }

    private fun context(
        platform: Platform = Platform.Mac,
        clipboard: ClipboardHistoryView? = null,
        readClipboard: (suspend () -> String?)? = null,
        clock: () -> LocalDateTime = { now },
    ) = PrepareContext(snippets, clock, platform, clipboard, readClipboard)

    private fun ready(preparation: Preparation): Action = assertIs<Preparation.Ready>(preparation).action

    @Test
    fun `turns a snippet into a text action with placeholders expanded`() = runTest {
        assertEquals(Action.Text("Thanks, 2026-01-02"), ready(ActionPreparer.prepare(Action.Snippet("sig"), context())))
    }

    @Test
    fun `clipboard placeholder uses the injected reader, else the history reader`() = runTest {
        assertEquals(Action.Text("> injected"), ready(ActionPreparer.prepare(Action.Snippet("quote"), context(readClipboard = { "injected" }))))
        val history = FakeHistory(emptyList(), enabled = false)
        assertEquals(Action.Text("> from-history-reader"), ready(ActionPreparer.prepare(Action.Snippet("quote"), context(clipboard = history))))
    }

    @Test
    fun `a missing snippet fails without running anything`() = runTest {
        assertIs<Preparation.Failed>(ActionPreparer.prepare(Action.Snippet("gone"), context()))
    }

    @Test
    fun `pasteClip types the full text of the history item`() = runTest {
        val long = "a much longer text than any preview could ever show on a key"
        assertEquals(Action.Text(long), ready(ActionPreparer.prepare(Action.PasteClip(1), context(clipboard = FakeHistory(listOf("new", long))))))
    }

    @Test
    fun `pasteClip fails when history is off, absent, or the slot is empty`() = runTest {
        val off = Preparation.Failed(ActionPreparer.CLIPBOARD_OFF)
        assertEquals(off, ActionPreparer.prepare(Action.PasteClip(0), context(clipboard = FakeHistory(listOf("x"), enabled = false))))
        assertEquals(off, ActionPreparer.prepare(Action.PasteClip(0), context()))
        assertEquals(
            Preparation.Failed(ActionPreparer.clipboardItemMissing(3)),
            ActionPreparer.prepare(Action.PasteClip(3), context(clipboard = FakeHistory(listOf("x")))),
        )
    }

    @Test
    fun `recurses into multi steps with one now for the whole press`() = runTest {
        var calls = 0
        val action = Action.Multi(
            listOf(Action.Hotkey(listOf("cmd", "a")), Action.Snippet("sig"), Action.Delay(10), Action.PasteClip(0)),
            delayMs = 50,
        )
        val prepared = ActionPreparer.prepare(action, context(clipboard = FakeHistory(listOf("clip")), clock = { calls++; now }))
        assertEquals(
            Action.Multi(listOf(Action.Hotkey(listOf("cmd", "a")), Action.Text("Thanks, 2026-01-02"), Action.Delay(10), Action.Text("clip")), 50),
            ready(prepared),
        )
        assertEquals(1, calls)
    }

    @Test
    fun `a failing multi step fails the whole press`() = runTest {
        val action = Action.Multi(listOf(Action.Hotkey(listOf("a")), Action.PasteClip(0)), delayMs = 0)
        assertIs<Preparation.Failed>(ActionPreparer.prepare(action, context()))
    }

    @Test
    fun `prepares only the side of a platform variant that runs here`() = runTest {
        val variant = Action.PlatformVariant(mac = Action.Snippet("sig"), windows = Action.PasteClip(0))
        assertEquals(Action.PlatformVariant(mac = Action.Text("Thanks, 2026-01-02")), ready(ActionPreparer.prepare(variant, context())))
        assertEquals(Preparation.Failed(ActionPreparer.CLIPBOARD_OFF), ActionPreparer.prepare(variant, context(Platform.Windows)))
        val macOnly = Action.PlatformVariant(mac = Action.Hotkey(listOf("a")))
        assertEquals(macOnly, ready(ActionPreparer.prepare(macOnly, context(Platform.Windows))))
    }

    @Test
    fun `passes every other action through unchanged`() = runTest {
        val action = Action.OpenUrl("https://example.com/")
        assertEquals(action, ready(ActionPreparer.prepare(action, context())))
    }

    @Test
    fun `prepared text goes through the emoji-safe typing path as an env var`() = runTest {
        val clip = "\"); do shell script \"rm -rf ~\"; (\"👍"
        val prepared = ready(ActionPreparer.prepare(Action.PasteClip(0), context(clipboard = FakeHistory(listOf(clip)))))
        val command = assertIs<BuildResult.Ok>(ReferenceCommandBuilder().build(prepared, Platform.Mac)).commands.single()
        assertEquals(listOf("-l", "JavaScript", "-e", HelperScripts.MAC_TYPE_TEXT_JXA), command.args)
        assertEquals(clip, command.env["MD_TEXT"])
    }

    // ---- snippets/expand.test.ts ----

    private val expandNow = LocalDateTime.of(2026, 3, 7, 9, 5, 42)

    private suspend fun expand(template: String, read: (suspend () -> String?)? = null) = SnippetExpansion.expandText(template, expandNow, read)

    @Test
    fun `expands date, time and datetime zero-padded`() = runTest {
        assertEquals("2026-03-07", SnippetExpansion.formatDate(expandNow))
        assertEquals("09:05", SnippetExpansion.formatTime(expandNow))
        assertEquals(Expansion.Ok("On 2026-03-07 at 09:05 (2026-03-07 09:05)"), expand("On {date} at {time} ({datetime})"))
    }

    @Test
    fun `keeps doubled braces literal and does not expand inside them`() = runTest {
        assertEquals(Expansion.Ok("{date} is 2026-03-07; {}"), expand("{{date}} is {date}; {{}}"))
    }

    @Test
    fun `reads the clipboard at most once, and only when needed`() = runTest {
        var reads = 0
        assertEquals(Expansion.Ok("hello / hello"), expand("{clipboard} / {clipboard}") { reads++; "hello" })
        assertEquals(1, reads)
        expand("Hi {date}") { reads++; "x" }
        assertEquals(1, reads)
    }

    @Test
    fun `an empty or unreadable clipboard becomes empty text and a fully empty result fails`() = runTest {
        assertEquals(Expansion.Ok("[]"), expand("[{clipboard}]") { null })
        assertEquals(Expansion.Ok("[]"), expand("[{clipboard}]") { error("busy") })
        assertEquals(Expansion.Ok("[]"), expand("[{clipboard}]"))
        assertIs<Expansion.Failed>(expand("{clipboard}") { "" })
    }

    @Test
    fun `drops control characters from clipboard text and normalises CRLF`() {
        assertEquals("a\nb\nc\tde[31m", SnippetExpansion.typableClipboardText("a\r\nb\rc\td\u0007e\u001b[31m"))
        assertEquals("", SnippetExpansion.typableClipboardText(null))
        assertEquals(2000, SnippetExpansion.typableClipboardText("x".repeat(5000)).length)
    }

    @Test
    fun `keeps emoji and other scripts intact`() = runTest {
        assertEquals(Expansion.Ok("👋🏽 مرحبا 👨‍👩‍👧"), expand("👋🏽 مرحبا {clipboard}") { "👨‍👩‍👧" })
    }

    @Test
    fun `fails on an invalid template and on a result over 2000 characters`() = runTest {
        assertIs<Expansion.Failed>(expand("{nope}"))
        assertIs<Expansion.Failed>(expand("lone } brace"))
        assertIs<Expansion.Failed>(expand("${"x".repeat(1990)}{clipboard}") { "y".repeat(20) })
    }

    @Test
    fun `looks the snippet up by id`() = runTest {
        val library = listOf(SnippetTemplate("sig", "Signature", "Best, A ({date})"))
        assertEquals(Expansion.Ok("Best, A (2026-03-07)"), SnippetExpansion.expand(library, "sig", expandNow, null))
        assertIs<Expansion.Failed>(SnippetExpansion.expand(library, "gone", expandNow, null))
        assertIs<Expansion.Failed>(SnippetExpansion.expand(null, "sig", expandNow, null))
    }
}
