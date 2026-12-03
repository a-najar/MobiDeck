package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.desktop.OpenFileResult
import dev.youdroid.mobideck.desktop.server.desktop.SystemFileOpener
import dev.youdroid.mobideck.desktop.server.desktop.openFileCommand
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryProfileStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingFileOpener
import dev.youdroid.mobideck.desktop.server.profiles.DeckFileLocks
import dev.youdroid.mobideck.desktop.server.profiles.DeckLibrary
import dev.youdroid.mobideck.desktop.server.profiles.StoreResult
import dev.youdroid.mobideck.desktop.server.storage.FileJsonDocumentStore
import dev.youdroid.mobideck.desktop.server.storage.FileProfileStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.ProfileStore
import dev.youdroid.mobideck.desktop.server.storage.encodeStorageJson
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** D9 ("Open profile.json") and D12 (one lock per deck file) on the real file stores. */
class DeckFileAccessTest {
    private val sample = Json.parseToJsonElement(FakeDeckEditorApi.SAMPLE_PROFILE) as JsonObject
    private val home: Path = Files.createTempDirectory("mobideck-deckfile-")
    private val profilePath: Path = home.resolve("profile.json")
    private val opener = RecordingFileOpener()

    @AfterTest
    fun tearDown() {
        home.toFile().deleteRecursively()
    }

    private fun TestScope.service(store: ProfileStore) =
        ProfileEditorService({ store }, ReferenceActionValidator, Platform.Mac, io = StandardTestDispatcher(testScheduler), fileOpener = opener)

    // ---- D9 -----------------------------------------------------------------------------

    @Test
    fun `open asks the opener for the active deck's file`() = runTest {
        Files.writeString(profilePath, encodeStorageJson(sample))
        val editor = service(FileProfileStore(profilePath))
        assertEquals(OpenFileResult.Opened, editor.openDeckFile())
        assertEquals(listOf(profilePath), opener.opened)
    }

    @Test
    fun `the opener's failure is the answer`() = runTest {
        Files.writeString(profilePath, encodeStorageJson(sample))
        opener.answer = OpenFileResult.Failed("no app")
        assertEquals(OpenFileResult.Failed("no app"), service(FileProfileStore(profilePath)).openDeckFile())
    }

    @Test
    fun `a missing file is not opened`() = runTest {
        val result = service(FileProfileStore(profilePath)).openDeckFile()
        assertTrue(assertIs<OpenFileResult.Failed>(result).message.contains("does not exist yet"))
        assertEquals(emptyList(), opener.opened)
    }

    @Test
    fun `a deck without a file cannot be opened`() = runTest {
        val result = service(InMemoryProfileStore(JsonDocument.Present(sample))).openDeckFile()
        assertEquals(OpenFileResult.Failed(DeckEditorApi.OPEN_UNAVAILABLE), result)
        assertEquals(emptyList(), opener.opened)
    }

    @Test
    fun `an invalid deck file is unavailable with its path, for the banner's Open button`() = runTest {
        Files.writeString(profilePath, "{ not json")
        val editor = service(FileProfileStore(profilePath))
        editor.reload()
        val unavailable = assertIs<DeckDocument.Unavailable>(editor.deck.value)
        assertEquals(profilePath, unavailable.path)
        assertEquals(OpenFileResult.Opened, editor.openDeckFile())
        assertEquals(listOf(profilePath), opener.opened)
    }

    @Test
    fun `open commands are argv only, per platform`() {
        val path = Paths.get("/Users/me/.mobideck/profile.json")
        assertEquals(listOf("/usr/bin/open", path.toString()), openFileCommand(path, Platform.Mac))
        assertEquals(listOf("explorer.exe", path.toString()), openFileCommand(path, Platform.Windows))
        assertEquals(listOf("xdg-open", path.toString()), openFileCommand(path, Platform.Unsupported))
    }

    @Test
    fun `the system opener reports a command that cannot start`() {
        val opener = SystemFileOpener(Platform.Mac) { throw IOException("not found") }
        val result = assertIs<OpenFileResult.Failed>(opener.open(profilePath))
        assertTrue(result.message.contains("profile.json"), result.message)
    }

    // ---- D12 ----------------------------------------------------------------------------

    @Test
    fun `two store instances of one file share one lock`() {
        assertSame(DeckFileLocks.forStore(FileProfileStore(profilePath)), DeckFileLocks.forStore(FileProfileStore(home.resolve("./profile.json"))))
        assertSame(DeckFileLocks.forPath(profilePath), DeckFileLocks.forStore(FileProfileStore(profilePath)))
        val memory = InMemoryProfileStore()
        assertSame(memory, DeckFileLocks.forStore(memory))
    }

    @Test
    fun `a rename that lands between the editor's read and write is kept, not lost`() = runTest {
        Files.writeString(profilePath, encodeStorageJson(sample))
        val library = DeckLibrary(home, ReferenceActionValidator)
        val store = InterleavingProfileStore(profilePath)
        val editor = service(store)
        editor.reload()
        var renamed: StoreResult<Unit>? = null
        var renamer: Thread? = null
        store.afterRead = {
            store.afterRead = null
            // Settings › Decks renames the deck while the editor is saving a key label.
            renamer = thread { renamed = library.rename("default", "Renamed") }.also { it.join(RACE_WINDOW_MS) }
        }

        assertIs<EditResult.Applied>(editor.apply(ProfileEdit.RenameKey("play", "Go")))
        assertNotNull(renamer).join()

        assertEquals(StoreResult.Ok(Unit), renamed)
        val saved = Json.parseToJsonElement(Files.readString(profilePath)) as JsonObject
        assertEquals("Renamed", saved["name"]?.jsonPrimitive?.content, "the rename was lost")
        assertTrue(Files.readString(profilePath).contains("\"Go\""), "the editor's edit was lost")
    }

    /** A file store that runs [afterRead] right after a read, to put another writer in the gap. */
    private class InterleavingProfileStore(path: Path) : FileJsonDocumentStore(path), ProfileStore {
        @Volatile var afterRead: (() -> Unit)? = null

        override fun read(): JsonDocument = super.read().also { afterRead?.invoke() }
    }

    private companion object {
        const val RACE_WINDOW_MS = 300L
    }
}
