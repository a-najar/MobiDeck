package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryProfileStore
import dev.youdroid.mobideck.desktop.server.storage.FileProfileStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.encodeStorageJson
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class ProfileEditorServiceTest {
    private val sample = Json.parseToJsonElement(FakeDeckEditorApi.SAMPLE_PROFILE) as JsonObject

    private fun kotlinx.coroutines.test.TestScope.service(store: InMemoryProfileStore, onWritten: () -> Unit = {}) =
        ProfileEditorService({ store }, ReferenceActionValidator, Platform.Mac, onWritten, StandardTestDispatcher(testScheduler))

    @Test
    fun `reload reads the deck, an edit is saved with unknown keys and announced`() = runTest {
        val store = InMemoryProfileStore(JsonDocument.Present(sample))
        var written = 0
        val editor = service(store) { written++ }
        editor.reload()
        assertIs<DeckDocument.Ready>(editor.deck.value)

        val result = editor.apply(ProfileEdit.RenameKey("play", "Go"))

        assertIs<EditResult.Applied>(result)
        assertEquals("play", result.keyId)
        val saved = (store.document as JsonDocument.Present).json
        assertEquals(JsonObject(mapOf("keep" to JsonPrimitive(true))), saved["x_custom"])
        assertEquals("Go", (editor.deck.value as DeckDocument.Ready).config.findKey("play")?.label)
        assertEquals(1, store.writes)
        assertEquals(1, written)
    }

    @Test
    fun `a refused edit writes nothing`() = runTest {
        val store = InMemoryProfileStore(JsonDocument.Present(sample))
        val editor = service(store)
        editor.reload()
        val result = editor.apply(ProfileEdit.RemovePage("main"))
        assertIs<EditResult.Rejected>(result)
        assertTrue(result.message.contains("Only empty pages"))
        assertEquals(0, store.writes)
    }

    @Test
    fun `an outside edit since the load is a conflict, never clobbered`() = runTest {
        val store = InMemoryProfileStore(JsonDocument.Present(sample))
        val editor = service(store)
        editor.reload()
        val outside = JsonObject(sample + ("name" to JsonPrimitive("Changed elsewhere")))
        store.document = JsonDocument.Present(outside)

        val result = editor.apply(ProfileEdit.AddPage("New"))

        assertEquals(EditResult.Conflict(ProfileEditorService.CONFLICT_MESSAGE), result)
        assertEquals(0, store.writes)
        assertEquals("Changed elsewhere", (editor.deck.value as DeckDocument.Ready).config.name)
        // The next edit, based on the reloaded deck, goes through.
        assertIs<EditResult.Applied>(editor.apply(ProfileEdit.AddPage("New")))
    }

    @Test
    fun `an edit composed on one deck is refused after a switch to another, even with the same key ids`() = runTest {
        // Review finding: a duplicated deck has the same key ids; a stale edit must not land in it.
        val decks = mapOf("default" to InMemoryProfileStore(JsonDocument.Present(sample)), "copy" to InMemoryProfileStore(JsonDocument.Present(sample)))
        var active = "default"
        val editor = ProfileEditorService({ decks.getValue(active) }, ReferenceActionValidator, Platform.Mac, {}, StandardTestDispatcher(testScheduler), { active })
        editor.reload()
        val guard = EditGuard.of(editor.deck.value)
        active = "copy" // switched by a phone; the editor has not reloaded yet

        val result = editor.apply(ProfileEdit.RenameKey("play", "Go"), guard)

        assertEquals(EditResult.Conflict(DECK_SWITCHED_MESSAGE), result)
        assertEquals(0, decks.getValue("copy").writes)
        assertEquals("copy", (editor.deck.value as DeckDocument.Ready).deckId)
        // Reloaded on the new deck, the panel's old guard still refuses; a fresh one goes through.
        assertEquals(EditResult.Conflict(DECK_SWITCHED_MESSAGE), editor.apply(ProfileEdit.RenameKey("play", "Go"), guard))
        assertIs<EditResult.Applied>(editor.apply(ProfileEdit.RenameKey("play", "Go"), EditGuard.of(editor.deck.value)))
        assertEquals(1, decks.getValue("copy").writes)
    }

    @Test
    fun `a steps edit is refused when the key's action changed since it was opened`() = runTest {
        val store = InMemoryProfileStore(JsonDocument.Present(sample))
        val editor = service(store)
        editor.reload()
        val guard = EditGuard.of(editor.deck.value, "play", KeyGesture.Tap)
        // A rename does not touch the action: the guard still holds.
        assertIs<EditResult.Applied>(editor.apply(ProfileEdit.RenameKey("play", "Go")))
        assertIs<EditResult.Applied>(editor.apply(ProfileEdit.RenameKey("play", "Again"), guard))
        // The picker replaced the action meanwhile.
        val mute = Json.parseToJsonElement("""{ "type": "media", "command": "mute" }""") as JsonObject
        assertIs<EditResult.Applied>(editor.apply(ProfileEdit.SetGestureAction("play", KeyGesture.Tap, mute)))

        assertEquals(EditResult.Conflict(KEY_CHANGED_MESSAGE), editor.apply(ProfileEdit.RenameKey("play", "Stale"), guard))
        assertIs<EditResult.Applied>(editor.apply(ProfileEdit.RemoveKey("play")))
        assertEquals(EditResult.Conflict(KEY_GONE_MESSAGE), editor.apply(ProfileEdit.RenameKey("play", "Stale"), guard))
    }

    @Test
    fun `missing and invalid files are unavailable`() = runTest {
        val store = InMemoryProfileStore()
        val editor = service(store)
        editor.reload()
        assertIs<DeckDocument.Unavailable>(editor.deck.value)
        assertIs<EditResult.Rejected>(editor.apply(ProfileEdit.AddPage("P")))

        store.document = JsonDocument.Present(JsonObject(mapOf("name" to JsonPrimitive("x"))))
        editor.reload()
        assertTrue((editor.deck.value as DeckDocument.Unavailable).message.contains("fix them first"))
    }

    @Test
    fun `the file store backs up a hand-formatted profile once, 0600`() {
        val dir = Files.createTempDirectory("mobideck-editor-")
        try {
            val path = dir.resolve("profile.json")
            val hand = sample.toString() // one line: not our formatting
            Files.writeString(path, hand)
            val store = FileProfileStore(path)
            store.write(sample)
            val backup = dir.resolve("profile.json.bak")
            assertEquals(hand, Files.readString(backup))
            if (Platform.current() != Platform.Windows) { // no POSIX modes on Windows
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(backup)))
            }
            assertEquals(encodeStorageJson(sample), Files.readString(path))

            Files.delete(backup)
            store.write(sample) // canonical now: no new backup
            assertFalse(Files.exists(backup))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
