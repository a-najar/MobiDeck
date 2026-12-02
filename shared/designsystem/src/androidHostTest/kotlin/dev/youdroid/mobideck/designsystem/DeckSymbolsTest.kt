package dev.youdroid.mobideck.designsystem

import dev.youdroid.mobideck.designsystem.icon.DECK_SYMBOL_NAMES
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckSymbolsTest {

    /** Names parsed from the v1.3 table in PROTOCOL.md, so the set can't drift from the spec. */
    private val specNames: List<String> by lazy {
        // Unit tests run with the app module as the working directory.
        val text = File("../../protocol/PROTOCOL.md").readText()
        val section = text.substringAfter("# v1.3", missingDelimiterValue = "")
        assertTrue("PROTOCOL.md has no v1.3 section", section.isNotEmpty())
        section.lineSequence()
            .dropWhile { !it.startsWith("| group |") }
            .drop(2) // header + separator
            .takeWhile { it.startsWith("|") }
            .flatMap { row -> Regex("`([a-z0-9-]+)`").findAll(row.substringAfter("|").substringAfter("|")).map { it.groupValues[1] } }
            .toList()
    }

    @Test
    fun `the spec table is parsed`() {
        assertTrue("expected the full v1.3 table, got ${specNames.size}", specNames.size > 60)
        assertTrue(specNames.containsAll(listOf("play-pause", "mission-control", "command")))
    }

    @Test
    fun `every name in the PROTOCOL md v1_3 table resolves to an icon`() {
        val missing = specNames.filter { deckSymbol(it) == null }
        assertTrue("no symbol for: $missing", missing.isEmpty())
    }

    @Test
    fun `DECK_SYMBOL_NAMES is exactly the spec table, in order`() {
        assertEquals(specNames, DECK_SYMBOL_NAMES)
    }

    @Test
    fun `unknown and null names return null`() {
        assertNull(deckSymbol("hologram"))
        assertNull(deckSymbol(""))
        assertNull(deckSymbol("Play"))
        assertNull(deckSymbol(null))
    }

    @Test
    fun `symbols are 24dp vectors on the 24 grid and are cached`() {
        DECK_SYMBOL_NAMES.forEach { name ->
            val icon = deckSymbol(name)
            assertNotNull(name, icon)
            icon!!
            assertEquals(name, 24f, icon.viewportWidth)
            assertEquals(name, 24f, icon.viewportHeight)
            assertTrue("$name is rebuilt on every lookup", icon === deckSymbol(name))
        }
    }
}
