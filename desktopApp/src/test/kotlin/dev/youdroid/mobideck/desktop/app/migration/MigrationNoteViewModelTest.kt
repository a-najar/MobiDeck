package dev.youdroid.mobideck.desktop.app.migration

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.fakes.FakeMigrationNotes
import dev.youdroid.mobideck.desktop.server.migration.MigrationNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationNoteViewModelTest {
    private val note = MigrationNote(pairedPhones = 2, decks = 3, dataFolder = "/Users/me/.mobideck")

    private fun TestScope.viewModel(notes: FakeMigrationNotes, channel: ReleaseChannel = ReleaseChannel.Beta) =
        MigrationNoteViewModel(notes, channel, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), userHome = "/Users/me")

    @Test
    fun `a pending note shows until Got it, which remembers it`() = runTest {
        val notes = FakeMigrationNotes(note)
        val vm = viewModel(notes)
        assertFalse(vm.state.value.visible, "nothing before load")
        vm.load()
        assertTrue(vm.state.value.visible)
        assertTrue("2 paired phones and 3 decks" in vm.state.value.message!!)
        vm.dismiss()
        assertFalse(vm.state.value.visible)
        assertEquals(1, notes.dismissals)
        vm.dismiss()
        assertEquals(1, notes.dismissals, "nothing more to dismiss")
        vm.load()
        assertFalse(vm.state.value.visible)
    }

    @Test
    fun `no note, nothing shown`() = runTest {
        val vm = viewModel(FakeMigrationNotes())
        vm.load()
        assertEquals(MigrationNoteUiState(), vm.state.value)
    }

    @Test
    fun `the text per channel`() {
        assertEquals(
            "MobiDeck Beta uses the same data folder as MobiDeck (~/.mobideck): 2 paired phones and 3 decks carried over. " +
                "Both apps can run side by side; phones paired with MobiDeck connect to the Beta without pairing again, " +
                "and a deck changed in one app changes in the other.",
            migrationNoteText(note, ReleaseChannel.Beta, "/Users/me"),
        )
        assertEquals(
            "This MobiDeck replaces the previous version and kept your setup in ~/.mobideck: 2 paired phones and 3 decks. Nothing needs pairing again.",
            migrationNoteText(note, ReleaseChannel.Stable, "/Users/me"),
        )
    }

    @Test
    fun `counts and folders read naturally`() {
        assertEquals("1 paired phone and 1 deck", keptSummary(MigrationNote(1, 1, "")))
        assertEquals("4 decks", keptSummary(MigrationNote(0, 4, "")))
        assertEquals("your settings", keptSummary(MigrationNote(0, 0, "")))
        assertEquals("~/.mobideck", displayFolder("/Users/me/.mobideck", "/Users/me"))
        assertEquals("/Users/meow/.mobideck", displayFolder("/Users/meow/.mobideck", "/Users/me"))
        assertEquals("/tmp/x", displayFolder("/tmp/x", ""))
    }
}
