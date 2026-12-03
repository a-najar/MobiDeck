package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.desktop.OpenFileResult
import java.nio.file.Path
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/**
 * The deck editor's port (next to [dev.youdroid.mobideck.desktop.server.api.CompanionApi]): the deck
 * being edited plus one command that applies a [ProfileEdit]. Implemented by [ProfileEditorService]
 * over the active deck's `ProfileStore`; view models are tested against `FakeDeckEditorApi`
 * (testFixtures).
 *
 * Saves are conflict-checked (an outside edit of profile.json since the last load is never
 * clobbered: the result is [EditResult.Conflict] and [deck] is reloaded), keep unknown JSON keys,
 * and are pushed to the phones right away (hot reload). Commands never block the caller's thread.
 */
interface DeckEditorApi {
    val deck: StateFlow<DeckDocument>

    /** Re-reads the deck from disk (after an outside edit, a profile switch, …). */
    suspend fun reload()

    /**
     * Applies [edit] to the deck on disk. With a [guard] (a panel that stayed open), the edit is
     * refused as [EditResult.Conflict] when the active deck or the guarded key action changed since.
     */
    suspend fun apply(edit: ProfileEdit, guard: EditGuard? = null): EditResult

    /** D9: opens the active deck's file (profile.json or profiles/<id>.json) in the user's editor. */
    suspend fun openDeckFile(): OpenFileResult = OpenFileResult.Failed(OPEN_UNAVAILABLE)

    companion object {
        const val OPEN_UNAVAILABLE = "Opening the deck file is not available here."
    }
}

sealed interface DeckDocument {
    data object Loading : DeckDocument

    /**
     * profile.json is missing or invalid; [message] is user-facing. The editor shows it instead of the
     * grid, with [path] (the active deck's file, when it has one) for "Open profile.json".
     */
    data class Unavailable(val message: String, val path: Path? = null) : DeckDocument

    /**
     * [profile] is the raw file (unknown keys included), [config] the validated view of it, [deckId]
     * the deck it belongs to ([DEFAULT_DECK_ID] = profile.json).
     */
    data class Ready(val profile: JsonObject, val config: ProfileConfig, val deckId: String = DEFAULT_DECK_ID) : DeckDocument

    companion object {
        /** profiles/switcher.ts `DEFAULT_PROFILE_ID`: the deck in profile.json. */
        const val DEFAULT_DECK_ID = "default"
    }
}

sealed interface EditResult {
    /** Saved and pushed to the phones. [pageId] / [keyId]: what the editor should select now. */
    data class Applied(val config: ProfileConfig, val pageId: String?, val keyId: String?) : EditResult

    /** The edit was refused (full page, name too long, …); nothing changed. */
    data class Rejected(val message: String) : EditResult

    /** profile.json changed on disk since it was loaded; the deck was reloaded and the edit not applied. */
    data class Conflict(val message: String) : EditResult
}
