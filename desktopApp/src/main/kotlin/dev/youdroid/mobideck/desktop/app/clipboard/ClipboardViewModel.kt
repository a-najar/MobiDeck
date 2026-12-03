package dev.youdroid.mobideck.desktop.app.clipboard

import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryState
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryStore
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.snippets.SnippetConfig
import dev.youdroid.mobideck.desktop.server.snippets.SnippetLimits
import dev.youdroid.mobideck.desktop.server.snippets.snippetList
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import dev.youdroid.mobideck.desktop.server.storage.SettingsLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The history switch as the window shows it (app/clipboard-model.ts `ClipboardSettingsView`). */
data class ClipboardSettingsView(
    /** False when this build has no clipboard history (the switch is then disabled). */
    val available: Boolean,
    val enabled: Boolean,
    val maxItems: Int,
    /** settings.json could not be used (history stays off); user-facing. */
    val problem: String? = null,
) {
    val minItems: Int get() = SettingsLimits.MIN_CLIPBOARD_ITEMS
    val maxItemsLimit: Int get() = SettingsLimits.MAX_CLIPBOARD_ITEMS

    /** The "Keep the last" stepper only matters while the history is on (renderer `clip-max`). */
    val maxItemsEnabled: Boolean get() = available && enabled

    /** The state pill (renderer `clip-state`). */
    val stateLine: String
        get() = when {
            !available -> "Not available in this build."
            enabled -> "On · last $maxItems copies, in memory only"
            else -> "Off"
        }

    companion object {
        /** clipboard-model.ts `clipboardSettingsView`. Never the items: they stay out of the window. */
        fun of(state: ClipboardHistoryState?): ClipboardSettingsView = ClipboardSettingsView(
            available = state != null,
            enabled = state?.settings?.enabled ?: false,
            maxItems = state?.settings?.maxItems ?: ClipboardHistorySettings().maxItems,
            problem = state?.problem,
        )
    }
}

/** The "New snippet" / "Edit snippet" dialog. [id] null = a new snippet. */
data class SnippetDraft(
    val id: String?,
    val name: String = "",
    val text: String = "",
    val error: String? = null,
    /** "Delete" was pressed once: the next press deletes (renderer `deleteArmed`, disarmed after 3 s). */
    val deleteArmed: Boolean = false,
) {
    val title: String get() = if (id == null) "New snippet" else "Edit snippet"
    val canDelete: Boolean get() = id != null
}

/** The snippet library of the active deck; null while the deck can't be read. */
data class SnippetLibraryView(val items: List<SnippetConfig>) {
    val canAdd: Boolean get() = items.size < SnippetLimits.MAX_SNIPPETS

    companion object {
        /** One line, at most [MAX_PREVIEW] chars (renderer `renderSnippetLibrary`). */
        fun preview(text: String): String {
            val clean = text.replace(Regex("\\s+"), " ").trim()
            return if (clean.length > MAX_PREVIEW) clean.take(MAX_PREVIEW - 1) + "…" else clean
        }

        const val MAX_PREVIEW = 60
    }
}

enum class ClipboardNoticeTone { Info, Error }

data class ClipboardNotice(val message: String, val tone: ClipboardNoticeTone = ClipboardNoticeTone.Info)

data class ClipboardUiState(
    val settings: ClipboardSettingsView,
    /** null: the deck is loading or unreadable ([deckProblem]). */
    val snippets: SnippetLibraryView? = null,
    val deckProblem: String? = null,
    val draft: SnippetDraft? = null,
    /** The last change could not be saved, or a page was added; user-facing. */
    val notice: ClipboardNotice? = null,
)

/**
 * The Clipboard screen's state holder (app/renderer/clipboard.ts + app/clipboard-model.ts): the
 * clipboard history switch and "keep the last n copies" over [ClipboardHistoryStore], and the snippet
 * library of the active deck through [DeckEditorApi] (`SetSnippet` / `RemoveSnippet`, re-validated and
 * conflict-checked like every edit), plus "Add Clipboard page". State is one [StateFlow]; intents are
 * plain functions; the ports do their I/O off the caller's thread.
 */
class ClipboardViewModel(
    private val history: ClipboardHistoryStore?,
    private val editor: DeckEditorApi,
    private val scope: CoroutineScope,
    private val disarmAfterMs: Long = DISARM_MS,
) {
    private val draft = MutableStateFlow<SnippetDraft?>(null)
    private val notice = MutableStateFlow<ClipboardNotice?>(null)
    private var disarm: Job? = null

    val state: StateFlow<ClipboardUiState> =
        combine(history?.state ?: flowOf(null), editor.deck, draft, notice) { historyState, deck, open, last ->
            ClipboardUiState(
                settings = ClipboardSettingsView.of(historyState),
                snippets = (deck as? DeckDocument.Ready)?.let { SnippetLibraryView(snippetList(it.profile["snippets"])) },
                deckProblem = (deck as? DeckDocument.Unavailable)?.message,
                draft = open,
                notice = last,
            )
        }.stateIn(scope, SharingStarted.Eagerly, ClipboardUiState(ClipboardSettingsView.of(history?.state?.value)))

    /** Reads settings.json (off the UI thread inside the store). The deck is loaded by the editor. */
    fun load() {
        val store = history ?: return
        scope.launch { store.load() }
    }

    // ---- clipboard history switch ----

    fun setHistoryEnabled(enabled: Boolean) = saveHistory { it.copy(enabled = enabled) }

    /** Clamped to 1..20, as the window's select offers. */
    fun setMaxItems(maxItems: Int) =
        saveHistory { it.copy(maxItems = maxItems.coerceIn(SettingsLimits.MIN_CLIPBOARD_ITEMS, SettingsLimits.MAX_CLIPBOARD_ITEMS)) }

    private fun saveHistory(change: (ClipboardHistorySettings) -> ClipboardHistorySettings) {
        val store = history ?: return
        scope.launch {
            val next = change(store.state.value.settings)
            if (next == store.state.value.settings) return@launch
            when (val result = store.saveSettings(next)) {
                SettingsResult.Saved -> notice.value = null
                is SettingsResult.Failed -> notice.value = ClipboardNotice(result.message, ClipboardNoticeTone.Error)
            }
        }
    }

    /** "Add Clipboard page": a page of paste keys for the most recent copies. */
    fun addClipboardPage() {
        scope.launch {
            notice.value = when (val result = editor.apply(ProfileEdit.AddClipboardPage())) {
                is EditResult.Applied -> ClipboardNotice(PAGE_ADDED)
                is EditResult.Rejected -> ClipboardNotice(result.message, ClipboardNoticeTone.Error)
                is EditResult.Conflict -> ClipboardNotice(result.message, ClipboardNoticeTone.Error)
            }
        }
    }

    fun dismissNotice() {
        notice.value = null
    }

    // ---- snippet library ----

    fun newSnippet() {
        if (state.value.snippets?.canAdd != true) return
        open(SnippetDraft(id = null))
    }

    fun editSnippet(id: String) {
        val snippet = state.value.snippets?.items?.firstOrNull { it.id == id } ?: return
        open(SnippetDraft(snippet.id, snippet.name, snippet.text))
    }

    fun setDraftName(name: String) = draft.update { it?.copy(name = name.take(SnippetLimits.MAX_NAME), error = null) }

    fun setDraftText(text: String) = draft.update { it?.copy(text = text.take(SnippetLimits.MAX_TEXT), error = null) }

    /**
     * Inserts a placeholder chip's [token] into the text at [selection] (the field's selection; null =
     * at the end), unless the text would get longer than the limit (renderer `insertAtCursor`).
     */
    fun insertPlaceholder(token: String, selection: IntRange? = null) = draft.update { current ->
        current ?: return@update null
        val text = current.text
        val start = selection?.first?.coerceIn(0, text.length) ?: text.length
        val end = selection?.let { (it.last + 1).coerceIn(start, text.length) } ?: start
        if (text.length - (end - start) + token.length > SnippetLimits.MAX_TEXT) return@update current
        current.copy(text = text.substring(0, start) + token + text.substring(end), error = null)
    }

    fun closeDraft() {
        disarmDelete()
        draft.value = null
    }

    /** Saves the dialog (renderer `submitSnippet`): blank fields are caught here, the rest by the edit. */
    fun saveDraft() {
        val current = draft.value ?: return
        when {
            current.name.isBlank() -> return showDraftError("Give the snippet a name.")
            current.text.isBlank() -> return showDraftError("Enter the text of the snippet.")
        }
        apply(ProfileEdit.SetSnippet(current.id, current.name, current.text))
    }

    /** First press arms, the second (within [disarmAfterMs]) deletes (renderer `deleteSnippet`). */
    fun deleteDraftSnippet() {
        val current = draft.value ?: return
        val id = current.id ?: return
        if (!current.deleteArmed) {
            draft.value = current.copy(deleteArmed = true)
            disarm?.cancel()
            disarm = scope.launch {
                delay(disarmAfterMs)
                draft.update { it?.copy(deleteArmed = false) }
            }
            return
        }
        disarmDelete()
        apply(ProfileEdit.RemoveSnippet(id))
    }

    private fun apply(edit: ProfileEdit) {
        scope.launch {
            when (val result = editor.apply(edit)) {
                is EditResult.Applied -> closeDraft()
                is EditResult.Rejected -> showDraftError(result.message)
                is EditResult.Conflict -> {
                    // The deck changed on disk and was reloaded: the dialog's snippet may be stale.
                    closeDraft()
                    notice.value = ClipboardNotice(result.message, ClipboardNoticeTone.Error)
                }
            }
        }
    }

    private fun open(next: SnippetDraft) {
        disarmDelete()
        draft.value = next
    }

    private fun showDraftError(message: String) = draft.update { it?.copy(error = message, deleteArmed = false) }

    private fun disarmDelete() {
        disarm?.cancel()
        disarm = null
        draft.update { it?.copy(deleteArmed = false) }
    }

    companion object {
        const val DISARM_MS = 3_000L
        const val PAGE_ADDED = "Added a Clipboard page. Its keys show your recent copies while clipboard history is on."

        /** The placeholder chips and their help (renderer `PLACEHOLDER_HELP`). */
        val PLACEHOLDERS: List<Pair<String, String>> = listOf(
            "{date}" to "Today, like 2026-03-07",
            "{time}" to "Now, like 09:05",
            "{datetime}" to "Both",
            "{clipboard}" to "What is on the clipboard",
        )
    }
}
