package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.profiles.DEFAULT_PROFILE_ID
import dev.youdroid.mobideck.desktop.server.profiles.DeckExport
import dev.youdroid.mobideck.desktop.server.profiles.ExportOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ImportPreview
import dev.youdroid.mobideck.desktop.server.profiles.ImportPreviewOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfileOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfileSummary
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesApi
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** In-memory [ProfilesApi]: a list of decks with the basic rules (default can't be removed, select switches). Open, so a test can override one command. */
open class FakeProfilesApi(
    decks: List<ProfileSummary> = listOf(ProfileSummary(DEFAULT_PROFILE_ID, "Default", active = true, isDefault = true, valid = true)),
) : ProfilesApi {
    override val profiles = MutableStateFlow(ProfilesState(active = decks.firstOrNull { it.active }?.id ?: DEFAULT_PROFILE_ID, profiles = decks))

    val selected = mutableListOf<String>()
    var nextPreview: ImportPreviewOutcome = ImportPreviewOutcome.Failed("This is not a valid MobiDeck deck file.")

    override suspend fun refresh() = Unit

    override suspend fun select(id: String): ProfileOutcome {
        if (profiles.value.profiles.none { it.id == id }) return ProfileOutcome.Failed("That deck no longer exists.")
        selected += id
        profiles.update { state -> state.copy(active = id, profiles = state.profiles.map { it.copy(active = it.id == id) }) }
        return ProfileOutcome.Done(id)
    }

    override suspend fun create(name: String): ProfileOutcome {
        val id = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "deck" }
        profiles.update { it.copy(profiles = it.profiles + ProfileSummary(id, name, active = false, isDefault = false, valid = true)) }
        return ProfileOutcome.Done(id)
    }

    override suspend fun duplicate(id: String, name: String): ProfileOutcome = create(name)

    override suspend fun rename(id: String, name: String): ProfileOutcome {
        profiles.update { state -> state.copy(profiles = state.profiles.map { if (it.id == id) it.copy(name = name) else it }) }
        return ProfileOutcome.Done(id)
    }

    override suspend fun remove(id: String): ProfileOutcome {
        if (id == DEFAULT_PROFILE_ID) return ProfileOutcome.Failed("The default deck can't be deleted.")
        profiles.update { state -> state.copy(profiles = state.profiles.filterNot { it.id == id }) }
        if (profiles.value.active == id) select(DEFAULT_PROFILE_ID)
        return ProfileOutcome.Done(id)
    }

    override suspend fun exportDeck(id: String): ExportOutcome =
        ExportOutcome.Exported(DeckExport("{\"format\":\"mobideck-deck\",\"version\":1}", "$id.mobideck", images = 0, warnings = emptyList()))

    override suspend fun previewImport(text: String): ImportPreviewOutcome = nextPreview

    override suspend fun commitImport(token: String, acceptRisky: Boolean): ProfileOutcome {
        val preview = (nextPreview as? ImportPreviewOutcome.Ready)?.preview ?: return ProfileOutcome.Failed("Preview the deck file again.")
        if (preview.token != token) return ProfileOutcome.Failed("Preview the deck file again.")
        if (preview.risky.isNotEmpty() && !acceptRisky) return ProfileOutcome.Failed("Confirm the actions this deck runs first.")
        return create(preview.name)
    }

    companion object {
        fun preview(name: String = "Imported", token: String = "t0k3n") = ImportPreview(token, name, pages = 1, keys = 2, images = 0, risky = emptyList())
    }
}
