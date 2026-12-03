package dev.youdroid.mobideck.desktop.app.decks

import dev.youdroid.mobideck.desktop.server.fakes.FakeProfilesApi
import dev.youdroid.mobideck.desktop.server.profiles.ExportOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ImportPreviewOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfileOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfileSummary
import dev.youdroid.mobideck.desktop.server.profiles.RiskyAction
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

/** In-memory file dialogs: what the user "picks", and what was saved. */
class FakeDeckFiles(var picked: PickedDeckFile? = null, var saveResult: SavedDeckFile = SavedDeckFile.Saved(Paths.get("/tmp/deck.mobideck.json"))) : DeckFiles {
    val saved = mutableListOf<Pair<String, String>>()

    override suspend fun pickImport(): PickedDeckFile? = picked

    override suspend fun saveExport(suggestedName: String, text: String): SavedDeckFile {
        saved += suggestedName to text
        return saveResult
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DecksViewModelTest {
    private val decks = listOf(
        ProfileSummary("default", "Default", active = true, isDefault = true, valid = true),
        ProfileSummary("stream", "Stream", active = false, isDefault = false, valid = true),
    )

    private fun TestScope.viewModel(api: FakeProfilesApi = FakeProfilesApi(decks), files: DeckFiles = FakeDeckFiles()) =
        DecksViewModel(api, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), files)

    @Test
    fun `select switches the active deck, an unknown one shows why`() = runTest {
        val api = FakeProfilesApi(decks)
        val vm = viewModel(api)
        vm.select("stream")
        assertEquals("stream", vm.state.value.profiles.active)
        assertEquals(listOf("stream"), api.selected)
        assertEquals(DecksMessage("“Stream” is now on your phones."), vm.state.value.message)
        vm.select("gone")
        assertEquals("That deck no longer exists.", vm.state.value.error)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `new deck - the name prompt creates it, a blank name just closes the prompt`() = runTest {
        val vm = viewModel()
        vm.startCreate()
        assertEquals(NamePrompt(NamePrompt.Kind.Create, "New deck", ""), vm.state.value.prompt)
        assertFalse(vm.state.value.prompt!!.canSubmit)
        vm.editPrompt("  Coding ")
        vm.submitPrompt()
        assertNull(vm.state.value.prompt)
        assertTrue(vm.state.value.profiles.profiles.any { it.name == "Coding" })
        assertEquals("Created “Coding”. Press Use to show it on your phones.", vm.state.value.message?.text)

        vm.startCreate()
        vm.editPrompt("   ")
        vm.submitPrompt()
        assertNull(vm.state.value.prompt)
        assertEquals(3, vm.state.value.profiles.profiles.size)
    }

    @Test
    fun `names are capped at the profile name limit`() = runTest {
        val vm = viewModel()
        vm.startCreate()
        vm.editPrompt("x".repeat(100))
        assertEquals(64, vm.state.value.prompt!!.value.length)
    }

    @Test
    fun `rename and duplicate start from the deck's name, an unchanged rename does nothing`() = runTest {
        val vm = viewModel()
        vm.startRename("stream")
        assertEquals(NamePrompt(NamePrompt.Kind.Rename, "Rename deck", "Stream", "stream"), vm.state.value.prompt)
        vm.submitPrompt()
        assertNull(vm.state.value.message, "same name: no command")
        vm.startRename("stream")
        vm.editPrompt("Streaming")
        vm.submitPrompt()
        assertEquals("Streaming", vm.state.value.profiles.profiles.single { it.id == "stream" }.name)

        vm.startDuplicate("stream")
        assertEquals("Streaming copy", vm.state.value.prompt?.value)
        vm.cancelPrompt()
        assertNull(vm.state.value.prompt)
    }

    @Test
    fun `delete takes two presses and falls back after three seconds`() = runTest {
        val vm = viewModel()
        vm.requestDelete("stream")
        assertEquals("stream", vm.state.value.armedDelete)
        advanceTimeBy(DecksViewModel.DELETE_ARM_MS + 1)
        assertNull(vm.state.value.armedDelete, "disarmed")
        assertEquals(2, vm.state.value.profiles.profiles.size)

        vm.requestDelete("stream")
        vm.requestDelete("stream")
        assertNull(vm.state.value.armedDelete)
        assertEquals(listOf("default"), vm.state.value.profiles.profiles.map { it.id })
        assertEquals("Deleted “Stream”.", vm.state.value.message?.text)
    }

    @Test
    fun `deleting the default deck shows why it can't`() = runTest {
        val vm = viewModel()
        vm.requestDelete("default")
        vm.requestDelete("default")
        assertEquals("The default deck can't be deleted.", vm.state.value.error)
    }

    @Test
    fun `export saves through the file dialog and warns about sharing, cancel says nothing`() = runTest {
        val files = FakeDeckFiles()
        val vm = viewModel(files = files)
        vm.export("stream")
        assertEquals("stream.mobideck", files.saved.single().first)
        assertTrue(vm.state.value.message!!.text.startsWith("Exported “Stream”. The file contains your keys’ actions"))

        vm.dismissMessage()
        files.saveResult = SavedDeckFile.Cancelled
        vm.export("stream")
        assertNull(vm.state.value.message)

        files.saveResult = SavedDeckFile.Failed("Cannot write x: disk full")
        vm.export("stream")
        assertEquals("Cannot write x: disk full", vm.state.value.error)
    }

    @Test
    fun `export mentions images that could not be included, and refusals`() = runTest {
        val api = object : FakeProfilesApi(decks) {
            var outcome: ExportOutcome = ExportOutcome.Exported(dev.youdroid.mobideck.desktop.server.profiles.DeckExport("{}", "Stream.mobideck.json", 1, listOf("pages[0].keys[0].image: image left out")))

            override suspend fun exportDeck(id: String): ExportOutcome = outcome
        }
        val vm = viewModel(api)
        vm.export("stream")
        assertTrue(vm.state.value.message!!.text.endsWith(" 1 image(s) could not be included."))
        api.outcome = ExportOutcome.Failed("This deck has errors; fix them before exporting it.")
        vm.export("stream")
        assertEquals("This deck has errors; fix them before exporting it.", vm.state.value.error)
    }

    @Test
    fun `import - preview, risky actions must be confirmed, then the deck is saved`() = runTest {
        val api = FakeProfilesApi(decks)
        val risky = FakeProfilesApi.preview("Shared").copy(risky = listOf(RiskyAction("pages[0].keys[0].action", RiskyAction.Kind.Shell, "make")))
        api.nextPreview = ImportPreviewOutcome.Ready(risky)
        val vm = viewModel(api, FakeDeckFiles(picked = PickedDeckFile.Read("{…}")))
        vm.pickImport()
        val dialog = assertNotNull(vm.state.value.importing)
        assertTrue(dialog.needsConfirmation)
        assertFalse(dialog.canSave)
        vm.commitImport()
        assertNotNull(vm.state.value.importing, "not saved without confirmation")

        vm.setImportConfirmed(true)
        vm.commitImport()
        assertNull(vm.state.value.importing)
        assertEquals("Imported “Shared”. Press Use to show it on your phones.", vm.state.value.message?.text)
        assertTrue(vm.state.value.profiles.profiles.any { it.name == "Shared" })
        assertEquals("default", vm.state.value.profiles.active, "an import never switches decks")
    }

    @Test
    fun `import - a refused commit stays open with the reason, bad files and cancel`() = runTest {
        val api = object : FakeProfilesApi(decks) {
            override suspend fun commitImport(token: String, acceptRisky: Boolean): ProfileOutcome = ProfileOutcome.Failed("This import expired. Choose the file again.")
        }
        api.nextPreview = ImportPreviewOutcome.Ready(FakeProfilesApi.preview())
        val files = FakeDeckFiles(picked = PickedDeckFile.Read("{}"))
        val vm = viewModel(api, files)
        vm.pickImport()
        vm.commitImport()
        assertEquals("This import expired. Choose the file again.", vm.state.value.importing?.error)
        vm.cancelImport()
        assertNull(vm.state.value.importing)

        files.picked = PickedDeckFile.Unreadable("That file is larger than 8 MiB; it is not a MobiDeck deck.")
        vm.pickImport()
        assertEquals("That file is larger than 8 MiB; it is not a MobiDeck deck.", vm.state.value.error)

        api.nextPreview = ImportPreviewOutcome.Failed("This is not a valid MobiDeck deck file:\n  - $: invalid JSON")
        files.picked = PickedDeckFile.Read("nope")
        vm.pickImport()
        assertTrue(vm.state.value.error!!.startsWith("This is not a valid MobiDeck deck file"))

        vm.dismissMessage()
        files.picked = null
        vm.pickImport()
        assertNull(vm.state.value.message)
        assertNull(vm.state.value.importing)
    }

    @Test
    fun `one command at a time - a second press while busy is ignored`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = object : FakeProfilesApi(decks) {
            override suspend fun select(id: String): ProfileOutcome {
                gate.await()
                return super.select(id)
            }
        }
        val vm = viewModel(api)
        vm.select("stream")
        assertTrue(vm.state.value.busy)
        assertFalse(vm.state.value.canCreate)
        vm.select("default")
        gate.complete(Unit)
        assertFalse(vm.state.value.busy)
        assertEquals(listOf("stream"), api.selected)
    }

    @Test
    fun `new deck is disabled at the maximum`() = runTest {
        val many = (1..50).map { ProfileSummary("d$it", "D$it", active = it == 1, isDefault = it == 1, valid = true) }
        assertFalse(viewModel(FakeProfilesApi(many)).state.value.canCreate)
    }

    @Test
    fun `readDeckFile refuses files larger than a deck file`() {
        val dir = Files.createTempDirectory("mobideck-deckfile-")
        try {
            val small = dir.resolve("small.json").also { Files.writeString(it, "{}") }
            assertEquals(PickedDeckFile.Read("{}"), readDeckFile(small))
            val big = dir.resolve("big.json").also { Files.write(it, ByteArray(8 * 1024 * 1024 + 1)) }
            assertIs<PickedDeckFile.Unreadable>(readDeckFile(big))
            assertIs<PickedDeckFile.Unreadable>(readDeckFile(dir.resolve("missing.json")))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `pure presenters`() {
        assertEquals("profile.json", deckSubtitle(decks[0]))
        assertNull(deckSubtitle(decks[1]))
        assertEquals("Has errors — fix the file to use it", deckSubtitle(decks[1].copy(valid = false)))
        assertEquals("2 page(s), 9 key(s), 1 image(s).", importSummary(2, 9, 1))
        assertEquals("Runs a command", riskLabel(RiskyAction.Kind.Shell))
        assertEquals("Opens an app", riskLabel(RiskyAction.Kind.OpenApp))
    }
}
