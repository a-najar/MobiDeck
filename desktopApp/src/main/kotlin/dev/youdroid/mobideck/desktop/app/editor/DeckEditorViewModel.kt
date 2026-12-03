package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalog
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.images.ImagesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeckEditorUiState(
    val loading: Boolean = true,
    /** Why the deck can't be edited (missing / invalid profile.json); the grid is hidden meanwhile. */
    val unavailable: String? = null,
    val deckName: String = "",
    val columns: Int = 0,
    val rows: Int = 0,
    val pages: List<PageTab> = emptyList(),
    val selectedPageId: String? = null,
    val cells: List<KeyCell> = emptyList(),
    val selectedKeyId: String? = null,
    /** The last edit was refused or hit a conflict; user-facing. */
    val notice: String? = null,
)

/**
 * The deck editor's state holder (FOUNDATION skeleton: load, page selection, key selection and a
 * generic [apply]). The EDITOR-UI agent grows it (key inspector, add / move / delete, folders,
 * drag-and-drop) and the ACTIONS agent adds the action picker on [catalog] / [apps].
 */
class DeckEditorViewModel(
    private val editor: DeckEditorApi,
    @Suppress("unused") private val catalog: ActionCatalog,
    @Suppress("unused") private val apps: InstalledAppsApi,
    @Suppress("unused") private val images: ImagesApi,
    private val platform: Platform,
    private val scope: CoroutineScope,
) {
    private data class Selection(val pageId: String? = null, val keyId: String? = null, val notice: String? = null)

    private val selection = MutableStateFlow(Selection())

    val state: StateFlow<DeckEditorUiState> =
        combine(editor.deck, selection, ::uiState).stateIn(scope, SharingStarted.Eagerly, uiState(editor.deck.value, Selection()))

    /** Loads the deck from disk (call when the screen is first shown, and after an outside change). */
    fun load() {
        scope.launch { editor.reload() }
    }

    fun selectPage(pageId: String) {
        selection.value = Selection(pageId = pageId)
    }

    fun selectKey(keyId: String?) {
        selection.value = selection.value.copy(keyId = keyId, notice = null)
    }

    fun dismissNotice() {
        selection.value = selection.value.copy(notice = null)
    }

    /** Applies [edit]; on success selects what the edit points at, else shows why not. */
    fun apply(edit: ProfileEdit) {
        scope.launch {
            selection.value = when (val result = editor.apply(edit)) {
                is EditResult.Applied -> Selection(result.pageId ?: selection.value.pageId, result.keyId)
                is EditResult.Rejected -> selection.value.copy(notice = result.message)
                is EditResult.Conflict -> selection.value.copy(notice = result.message)
            }
        }
    }

    private fun uiState(document: DeckDocument, selected: Selection): DeckEditorUiState = when (document) {
        DeckDocument.Loading -> DeckEditorUiState(loading = true)
        is DeckDocument.Unavailable -> DeckEditorUiState(loading = false, unavailable = document.message, notice = selected.notice)
        is DeckDocument.Ready -> {
            val config = document.config
            val tabs = pageTabs(config)
            val pageId = selected.pageId?.takeIf { id -> tabs.any { it.id == id } } ?: tabs.firstOrNull()?.id
            val cells = pageId?.let { keyCells(config, it, platform) }.orEmpty()
            DeckEditorUiState(
                loading = false,
                deckName = config.name,
                columns = config.columns,
                rows = config.rows,
                pages = tabs,
                selectedPageId = pageId,
                cells = cells,
                selectedKeyId = selected.keyId?.takeIf { id -> cells.any { it.keyId == id } },
                notice = selected.notice,
            )
        }
    }
}
