package dev.youdroid.mobideck.desktop.app.decks

import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.profiles.ExportOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ImportPreview
import dev.youdroid.mobideck.desktop.server.profiles.ImportPreviewOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfileOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesApi
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A line under the deck list: what just happened, or why it didn't. */
data class DecksMessage(val text: String, val isError: Boolean = false)

/** The inline name field of New / Rename / Duplicate. */
data class NamePrompt(val kind: Kind, val title: String, val value: String, val deckId: String? = null) {
    enum class Kind { Create, Rename, Duplicate }

    val canSubmit: Boolean get() = value.isNotBlank()
}

/** An import waiting for the user: what the file contains and whether its risky actions were confirmed. */
data class ImportDialog(val preview: ImportPreview, val confirmed: Boolean = false, val error: String? = null) {
    val needsConfirmation: Boolean get() = preview.risky.isNotEmpty()
    val canSave: Boolean get() = !needsConfirmation || confirmed
}

/** Everything the Decks section draws (Electron: app/renderer/profiles.ts). */
data class DecksUiState(
    val profiles: ProfilesState,
    val busy: Boolean = false,
    val message: DecksMessage? = null,
    val prompt: NamePrompt? = null,
    /** The deck whose Delete was pressed once; a second press within [DecksViewModel.DELETE_ARM_MS] deletes. */
    val armedDelete: String? = null,
    val importing: ImportDialog? = null,
) {
    val error: String? get() = message?.takeIf { it.isError }?.text
    val canCreate: Boolean get() = !busy && profiles.profiles.size < profiles.max
}

/**
 * The Decks section's state holder over [ProfilesApi] and the file dialogs ([DeckFiles]): switch,
 * new, rename, duplicate, two-step delete, export and import with a preview that must confirm every
 * command or app the deck would run. One command at a time ([DecksUiState.busy]); every outcome ends
 * in [DecksUiState.message]. Reference: desktop-companion/app/renderer/profiles.ts.
 */
class DecksViewModel(
    private val profiles: ProfilesApi,
    private val scope: CoroutineScope,
    private val files: DeckFiles = AwtDeckFiles(),
) {
    private val local = MutableStateFlow(DecksUiState(profiles.profiles.value))
    private var disarm: Job? = null

    val state: StateFlow<DecksUiState> = combine(profiles.profiles, local) { decks, ui -> ui.copy(profiles = decks) }
        .stateIn(scope, SharingStarted.Eagerly, local.value)

    fun load() {
        scope.launch { profiles.refresh() }
    }

    fun select(id: String) {
        val name = nameOf(id)
        run("“$name” is now on your phones.") { profiles.select(id) }
    }

    // ---- name prompt ----

    fun startCreate() = openPrompt(NamePrompt(NamePrompt.Kind.Create, "New deck", ""))

    fun startRename(id: String) = openPrompt(NamePrompt(NamePrompt.Kind.Rename, "Rename deck", nameOf(id), id))

    fun startDuplicate(id: String) =
        openPrompt(NamePrompt(NamePrompt.Kind.Duplicate, "Duplicate deck", "${nameOf(id)} copy".take(ProfileLimits.MAX_PROFILE_NAME), id))

    fun editPrompt(value: String) = local.update { ui -> ui.copy(prompt = ui.prompt?.copy(value = value.take(ProfileLimits.MAX_PROFILE_NAME))) }

    fun cancelPrompt() = local.update { it.copy(prompt = null) }

    fun submitPrompt() {
        val prompt = local.value.prompt ?: return
        val name = prompt.value.trim()
        if (name.isEmpty()) return cancelPrompt()
        local.update { it.copy(prompt = null) }
        when (prompt.kind) {
            NamePrompt.Kind.Create -> run("Created “$name”. Press Use to show it on your phones.") { profiles.create(name) }
            NamePrompt.Kind.Duplicate -> run("Created “$name”.") { profiles.duplicate(prompt.deckId.orEmpty(), name) }
            NamePrompt.Kind.Rename -> if (name != nameOf(prompt.deckId.orEmpty())) run(null) { profiles.rename(prompt.deckId.orEmpty(), name) }
        }
    }

    private fun openPrompt(prompt: NamePrompt) = local.update { it.copy(prompt = prompt, armedDelete = null) }

    // ---- delete (two presses) ----

    fun requestDelete(id: String) {
        if (local.value.armedDelete == id) {
            disarm?.cancel()
            local.update { it.copy(armedDelete = null) }
            val name = nameOf(id)
            run("Deleted “$name”.") { profiles.remove(id) }
            return
        }
        local.update { it.copy(armedDelete = id) }
        disarm?.cancel()
        disarm = scope.launch {
            delay(DELETE_ARM_MS)
            local.update { if (it.armedDelete == id) it.copy(armedDelete = null) else it }
        }
    }

    // ---- export / import ----

    fun export(id: String) = exclusive {
        val name = nameOf(id)
        when (val exported = profiles.exportDeck(id)) {
            is ExportOutcome.Failed -> say(exported.message, isError = true)
            is ExportOutcome.Exported -> when (val saved = files.saveExport(exported.export.fileName, exported.export.text)) {
                SavedDeckFile.Cancelled -> Unit
                is SavedDeckFile.Failed -> say(saved.message, isError = true)
                is SavedDeckFile.Saved -> {
                    val left = exported.export.warnings.size
                    val note = if (left > 0) " $left image(s) could not be included." else ""
                    say("Exported “$name”. The file contains your keys’ actions — share it only with people you trust.$note")
                }
            }
        }
    }

    fun pickImport() = exclusive {
        when (val picked = files.pickImport()) {
            null -> Unit
            is PickedDeckFile.Unreadable -> say(picked.message, isError = true)
            is PickedDeckFile.Read -> when (val preview = profiles.previewImport(picked.text)) {
                is ImportPreviewOutcome.Failed -> say(preview.message, isError = true)
                is ImportPreviewOutcome.Ready -> local.update { it.copy(importing = ImportDialog(preview.preview), message = null) }
            }
        }
    }

    fun setImportConfirmed(confirmed: Boolean) = local.update { ui -> ui.copy(importing = ui.importing?.copy(confirmed = confirmed)) }

    fun cancelImport() = local.update { it.copy(importing = null) }

    fun commitImport() {
        val dialog = local.value.importing ?: return
        if (!dialog.canSave) return
        exclusive {
            when (val outcome = profiles.commitImport(dialog.preview.token, acceptRisky = dialog.needsConfirmation && dialog.confirmed)) {
                is ProfileOutcome.Failed -> local.update { ui -> ui.copy(importing = ui.importing?.copy(error = outcome.message)) }
                is ProfileOutcome.Done -> {
                    local.update { it.copy(importing = null) }
                    say("Imported “${dialog.preview.name}”. Press Use to show it on your phones.")
                }
            }
        }
    }

    fun dismissMessage() = local.update { it.copy(message = null) }

    // ---------------------------------------------------------------------------------------------

    private fun nameOf(id: String): String = state.value.profiles.profiles.firstOrNull { it.id == id }?.name ?: id

    private fun say(text: String, isError: Boolean = false) = local.update { it.copy(message = DecksMessage(text, isError)) }

    /** One profile command at a time; [success] (if any) is shown when it worked. */
    private fun run(success: String?, command: suspend () -> ProfileOutcome) = exclusive {
        when (val outcome = command()) {
            is ProfileOutcome.Failed -> say(outcome.message, isError = true)
            is ProfileOutcome.Done -> success?.let(::say)
        }
    }

    private fun exclusive(block: suspend () -> Unit) {
        if (local.value.busy) return
        local.update { it.copy(busy = true) }
        scope.launch {
            try {
                block()
            } finally {
                local.update { it.copy(busy = false) }
                profiles.refresh()
            }
        }
    }

    companion object {
        /** profiles.ts: an armed Delete falls back after 3 s. */
        const val DELETE_ARM_MS = 3_000L
    }
}
