package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.desktop.FileOpener
import dev.youdroid.mobideck.desktop.server.desktop.OpenFileResult
import dev.youdroid.mobideck.desktop.server.desktop.SystemFileOpener
import dev.youdroid.mobideck.desktop.server.profiles.DeckFileLocks
import dev.youdroid.mobideck.desktop.server.storage.FileJsonDocumentStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.ProfileStore
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [DeckEditorApi] over the active deck's [ProfileStore]. Reference: the `profile:edit` IPC handler of
 * desktop-companion/app/main.ts with `applyEdit` + `writeProfile` (src/profile-editor.ts).
 *
 * - [activeProfile] is asked on every load and save, so a profile switch (PROFILES agent) only has
 *   to call [reload].
 * - A save writes the raw JSON returned by [ProfileEdits.apply] (unknown keys at every level kept),
 *   then calls [onWritten] so the companion pushes the new deck to phones at once instead of at its
 *   next file poll.
 * - The read-check-write of a save holds the deck file's [DeckFileLocks] lock, which `DeckLibrary`'s
 *   rename / delete share (D12), so neither can land between the other's read and write.
 * - [openDeckFile] opens the active deck's file through [fileOpener] on [io] (D9).
 */
class ProfileEditorService(
    private val activeProfile: () -> ProfileStore,
    private val validator: ActionValidator,
    private val platform: Platform,
    private val onWritten: () -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The id of the deck [activeProfile] returns (stamped on [DeckDocument.Ready] for [EditGuard]s). */
    private val activeDeckId: () -> String = { DeckDocument.DEFAULT_DECK_ID },
    private val fileOpener: FileOpener = SystemFileOpener(),
) : DeckEditorApi {
    private val lock = Mutex()
    private val mutableDeck = MutableStateFlow<DeckDocument>(DeckDocument.Loading)
    override val deck: StateFlow<DeckDocument> = mutableDeck.asStateFlow()

    override suspend fun reload() = withContext(io) {
        lock.withLock {
            val id = activeDeckId()
            val store = activeProfile()
            mutableDeck.value = load(store.read(), id, store.filePath())
        }
    }

    override suspend fun openDeckFile(): OpenFileResult = withContext(io) {
        val path = activeProfile().filePath() ?: return@withContext OpenFileResult.Failed(DeckEditorApi.OPEN_UNAVAILABLE)
        if (!Files.exists(path)) return@withContext OpenFileResult.Failed("${path.fileName} does not exist yet. Start the server once to create it.")
        fileOpener.open(path)
    }

    override suspend fun apply(edit: ProfileEdit, guard: EditGuard?): EditResult = withContext(io) {
        lock.withLock {
            val id = activeDeckId()
            val store = activeProfile()
            synchronized(DeckFileLocks.forStore(store)) { applyLocked(store, id, edit, guard) }
        }
    }

    /** One read-check-write of [store], under its file lock. */
    private fun applyLocked(store: ProfileStore, id: String, edit: ProfileEdit, guard: EditGuard?): EditResult {
        val onDisk = store.read()
        val base = mutableDeck.value as? DeckDocument.Ready
        if (base == null || base.deckId != id || onDisk != JsonDocument.Present(base.profile)) {
            // Never clobber an outside edit (or write into a deck switched to meanwhile): show what
            // is on disk and let the user redo the change.
            mutableDeck.value = load(onDisk, id, store.filePath())
            return if (base == null) unavailable() else EditResult.Conflict(if (base.deckId != id) DECK_SWITCHED_MESSAGE else CONFLICT_MESSAGE)
        }
        guardConflict(guard, base)?.let { return EditResult.Conflict(it) }
        return when (val outcome = ProfileEdits.apply(base.profile, edit, platform, validator)) {
            is EditOutcome.Failed -> EditResult.Rejected(outcome.message)
            is EditOutcome.Ok -> save(store, outcome, id)
        }
    }

    private fun save(store: ProfileStore, outcome: EditOutcome.Ok, deckId: String): EditResult {
        try {
            store.write(outcome.profile)
        } catch (e: IOException) {
            return EditResult.Rejected("Cannot save profile.json: ${e.message}")
        }
        mutableDeck.value = DeckDocument.Ready(outcome.profile, outcome.config, deckId)
        onWritten()
        return EditResult.Applied(outcome.config, outcome.pageId, outcome.keyId)
    }

    private fun unavailable(): EditResult =
        EditResult.Rejected((mutableDeck.value as? DeckDocument.Unavailable)?.message ?: "The deck is not loaded yet.")

    private fun load(document: JsonDocument, deckId: String, path: Path?): DeckDocument = when (document) {
        JsonDocument.Missing -> DeckDocument.Unavailable("profile.json does not exist yet. Start the server once to create it.", path)
        is JsonDocument.Invalid -> DeckDocument.Unavailable("profile.json cannot be read: ${document.reason}", path)
        is JsonDocument.Present -> when (val result = validateProfileConfig(document.json, validator)) {
            is ConfigResult.Ok -> DeckDocument.Ready(document.json, result.config, deckId)
            is ConfigResult.Invalid -> DeckDocument.Unavailable("profile.json has errors; fix them first:\n${formatErrors(result.errors)}", path)
        }
    }

    private fun ProfileStore.filePath(): Path? = (this as? FileJsonDocumentStore)?.path

    companion object {
        /** profile-editor.ts `CONFLICT_MESSAGE`. */
        const val CONFLICT_MESSAGE = "profile.json changed on disk — reloaded. Your last change was not applied; try it again."
    }
}
