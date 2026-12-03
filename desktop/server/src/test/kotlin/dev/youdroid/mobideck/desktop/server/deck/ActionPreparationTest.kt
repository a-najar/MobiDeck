package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.actions.ActionPreparer
import dev.youdroid.mobideck.desktop.server.actions.ClipboardHistoryView
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.SnippetTemplate
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** D4: `snippet` / `pasteClip` are prepared at press time (server.ts `handlePress` → prepareAction). */
class ActionPreparationTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private val now = LocalDateTime.of(2026, 1, 2, 9, 5)
    private val snippets = listOf(SnippetTemplate("sig", "Signature", "Thanks, {date}"))
    private val builder = FakeCommandBuilder()
    private val runner = RecordingActionRunner()

    private class History(private val items: List<String>) : ClipboardHistoryView {
        override val enabled = true

        override fun item(index: Int): String? = items.getOrNull(index)
    }

    @Test
    fun `a snippet key types its expanded text`() = runBlocking {
        val execution = ActionExecution(builder, runner, Platform.Mac, now = { now })
        assertEquals(RunOutcome.Ran(ok = true), execution.run(json("""{"type":"snippet","snippet":"sig"}"""), snippets))
        assertEquals(json("""{"type":"text","text":"Thanks, 2026-01-02"}"""), builder.built.single().first)
    }

    @Test
    fun `steps of a multi and this computer's variant side are prepared, other steps unchanged`() = runBlocking {
        val execution = ActionExecution(builder, runner, Platform.Mac, now = { now })
        val multi = json("""{"mac":{"type":"multi","delayMs":0,"actions":[{"type":"hotkey","keys":["cmd","a"]},{"type":"snippet","snippet":"sig"}]}}""")
        execution.run(multi, snippets)
        assertEquals(
            json("""{"mac":{"type":"multi","delayMs":0,"actions":[{"type":"hotkey","keys":["cmd","a"]},{"type":"text","text":"Thanks, 2026-01-02"}]}}"""),
            builder.built.single().first,
        )
    }

    @Test
    fun `a missing snippet or clipboard item answers without running or counting as a key failure`() = runBlocking {
        val execution = ActionExecution(builder, runner, Platform.Mac, now = { now })
        assertEquals(
            RunOutcome.Unavailable("This snippet no longer exists on the computer"),
            execution.run(json("""{"type":"snippet","snippet":"gone"}"""), snippets),
        )
        // No clipboard history until phase 4: "off", as in the reference without history.
        assertEquals(RunOutcome.Unavailable(ActionPreparer.CLIPBOARD_OFF), execution.run(json("""{"type":"pasteClip","index":0}""")))
        assertTrue(builder.built.isEmpty())
        assertTrue(runner.runs.isEmpty())
    }

    @Test
    fun `paste clip types the history item when history is on`() = runBlocking {
        val execution = ActionExecution(builder, runner, Platform.Mac, now = { now }, clipboard = History(listOf("newest", "older")))
        execution.run(json("""{"type":"pasteClip","index":1}"""))
        assertEquals(json("""{"type":"text","text":"older"}"""), builder.built.single().first)
    }

    @Test
    fun `actions without press-time steps reach the builder untouched`() = runBlocking {
        val execution = ActionExecution(builder, runner, Platform.Mac, now = { error("no clock for plain actions") })
        val plain = json("""{"type":"openUrl","url":"https://example.com","x_custom":1}""")
        execution.run(plain, snippets)
        assertEquals(plain, builder.built.single().first)
        assertFalse(ActionExecution.needsPreparation(plain))
        assertTrue(ActionExecution.needsPreparation(json("""{"windows":{"type":"pasteClip","index":0}}""")))
    }

    @Test
    fun `snippet templates come from the profile's raw library, malformed entries skipped`() {
        val raw = Json.parseToJsonElement("""[{"id":"a","name":"A","text":"x"},{"id":"b","text":"y"},{"name":"no id","text":"z"},5]""")
        assertEquals(listOf(SnippetTemplate("a", "A", "x"), SnippetTemplate("b", "b", "y")), snippetTemplates(raw))
        assertEquals(emptyList(), snippetTemplates(null))
    }
}
