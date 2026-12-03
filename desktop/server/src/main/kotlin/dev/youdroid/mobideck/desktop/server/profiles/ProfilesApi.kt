package dev.youdroid.mobideck.desktop.server.profiles

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Several decks on one computer, and deck files to share. Reference: desktop-companion/src/profiles/
// (store.ts, manager.ts, switcher.ts, bundle.ts, import.ts, export.ts). Storage contract (same files
// as the Electron build): `<home>/profile.json` is the deck with id "default"; further decks are
// `<home>/profiles/<id>.json`; the active id is settings.json `activeProfile` (absent = default).
// The PROFILES-IMAGES agent implements it and makes `select` publish the deck to phones.

const val DEFAULT_PROFILE_ID = "default"

/** store.ts `MAX_PROFILES` (the wire `profiles` message carries at most 50). */
const val MAX_PROFILES = 50

data class ProfileSummary(
    val id: String,
    /** The `name` inside the file; the id when it can't be read. */
    val name: String,
    val active: Boolean,
    /** profile.json: can't be deleted. */
    val isDefault: Boolean,
    /** False: the file is not a valid profile (it can't be selected until fixed); [error] says why. */
    val valid: Boolean,
    val error: String? = null,
)

data class ProfilesState(
    val active: String = DEFAULT_PROFILE_ID,
    /** Default first, then the others by name. */
    val profiles: List<ProfileSummary> = emptyList(),
    val max: Int = MAX_PROFILES,
)

sealed interface ProfileOutcome {
    data class Done(val id: String) : ProfileOutcome

    data class Failed(val message: String) : ProfileOutcome
}

/** An action of an imported deck the user must confirm (bundle.ts `RiskyAction`). */
data class RiskyAction(
    /** Where in the profile, e.g. `pages[0].keys[3].action`. */
    val path: String,
    val kind: Kind,
    val detail: String,
) {
    enum class Kind { Shell, OpenApp }
}

data class ImportPreview(
    /** Pass back to [ProfilesApi.commitImport]; single use, expires after 10 minutes. */
    val token: String,
    val name: String,
    val pages: Int,
    val keys: Int,
    val images: Int,
    val risky: List<RiskyAction>,
)

sealed interface ImportPreviewOutcome {
    data class Ready(val preview: ImportPreview) : ImportPreviewOutcome

    data class Failed(val message: String) : ImportPreviewOutcome
}

/** A `.mobideck` deck file (bundle.ts format `mobideck-deck` v1, images embedded). */
data class DeckExport(val text: String, val fileName: String, val images: Int, val warnings: List<String>)

sealed interface ExportOutcome {
    data class Exported(val export: DeckExport) : ExportOutcome

    data class Failed(val message: String) : ExportOutcome
}

/**
 * The Decks section's port (manager.ts `ProfileManager`). Ids and names are re-checked by the
 * implementation; every command does its file work off the caller's thread.
 */
interface ProfilesApi {
    val profiles: StateFlow<ProfilesState>

    suspend fun refresh()

    /** Makes [id] the active deck for the whole computer and pushes it to every phone. */
    suspend fun select(id: String): ProfileOutcome

    /** A new deck with one empty page (the active deck's grid). */
    suspend fun create(name: String): ProfileOutcome

    suspend fun duplicate(id: String, name: String): ProfileOutcome

    suspend fun rename(id: String, name: String): ProfileOutcome

    /** The default deck can't be deleted; deleting the active one selects the default. */
    suspend fun remove(id: String): ProfileOutcome

    suspend fun exportDeck(id: String): ExportOutcome

    suspend fun previewImport(text: String): ImportPreviewOutcome

    /** [acceptRisky] must be true when the preview listed risky actions. */
    suspend fun commitImport(token: String, acceptRisky: Boolean): ProfileOutcome
}

/** Stand-in until the profiles port lands: only the default deck, nothing can change. */
class SingleDeckProfiles(name: String = "Default") : ProfilesApi {
    private val state = MutableStateFlow(
        ProfilesState(profiles = listOf(ProfileSummary(DEFAULT_PROFILE_ID, name, active = true, isDefault = true, valid = true))),
    )
    override val profiles: StateFlow<ProfilesState> = state.asStateFlow()

    override suspend fun refresh() = Unit

    override suspend fun select(id: String): ProfileOutcome =
        if (id == DEFAULT_PROFILE_ID) ProfileOutcome.Done(id) else ProfileOutcome.Failed(NOT_YET)

    override suspend fun create(name: String): ProfileOutcome = ProfileOutcome.Failed(NOT_YET)

    override suspend fun duplicate(id: String, name: String): ProfileOutcome = ProfileOutcome.Failed(NOT_YET)

    override suspend fun rename(id: String, name: String): ProfileOutcome = ProfileOutcome.Failed(NOT_YET)

    override suspend fun remove(id: String): ProfileOutcome = ProfileOutcome.Failed(NOT_YET)

    override suspend fun exportDeck(id: String): ExportOutcome = ExportOutcome.Failed(NOT_YET)

    override suspend fun previewImport(text: String): ImportPreviewOutcome = ImportPreviewOutcome.Failed(NOT_YET)

    override suspend fun commitImport(token: String, acceptRisky: Boolean): ProfileOutcome = ProfileOutcome.Failed(NOT_YET)

    private companion object {
        const val NOT_YET = "Several decks are not available in this build yet."
    }
}
