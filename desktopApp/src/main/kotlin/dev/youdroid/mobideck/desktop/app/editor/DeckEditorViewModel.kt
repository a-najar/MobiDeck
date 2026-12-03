package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.ActionEntryView
import dev.youdroid.mobideck.desktop.server.catalog.ActionForm
import dev.youdroid.mobideck.desktop.server.catalog.ActionParams
import dev.youdroid.mobideck.desktop.server.catalog.CatalogBuild
import dev.youdroid.mobideck.desktop.server.catalog.CatalogContext
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.deck.keyIcon
import dev.youdroid.mobideck.desktop.server.desktop.OpenFileResult
import dev.youdroid.mobideck.desktop.server.editor.AppChoice
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.KeyStyle
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.editor.gestureBlocker
import dev.youdroid.mobideck.desktop.server.editor.singleOpenApp
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.images.ImagesApi
import dev.youdroid.mobideck.desktop.server.images.KeyImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

enum class NoticeTone { Info, Warning, Error }

/** A one-line message above the grid (refused edit, conflict, "Moved into …"). */
data class EditorNotice(val message: String, val tone: NoticeTone)

/** The text dialog (renderer.ts `ask`): new page, rename page, new folder. */
data class EditorPrompt(
    val kind: Kind,
    val title: String,
    val initial: String,
    val maxLength: Int,
    val hint: String,
    val confirm: String,
    /** Why the last submit was refused; the dialog stays open. */
    val error: String? = null,
) {
    sealed interface Kind {
        data object NewPage : Kind

        data class RenamePage(val pageId: String) : Kind

        data class NewFolder(val pageId: String, val slot: Int?) : Kind
    }
}

/** The icon chooser (renderer.ts `openIconChooser`). */
data class IconChooser(
    val keyId: String,
    val title: String,
    val query: String,
    val names: List<String>,
    /** The key's own icon name, or null when it is automatic. */
    val selected: String?,
    val note: String,
)

/** One of a key's gestures as the inspector lists it. */
data class GestureLine(val gesture: KeyGesture, val title: String, val detail: String? = null)

/** The selected key, as the inspector shows it. */
data class KeyInspector(
    val keyId: String,
    val label: String,
    /** "Opens a folder on the phone", "Action", … */
    val kind: String,
    /** The icon drawn on the key (explicit or automatic). */
    val icon: String?,
    val iconIsCustom: Boolean,
    val glyph: String?,
    val background: String?,
    /** The page this folder key opens, or null. */
    val folderPageId: String?,
    val isNavigation: Boolean,
    /** What tap / hold / double-tap run (absent gestures are not listed). */
    val gestures: List<GestureLine>,
    /** Why hold / double-tap can't be set on this key, or null. */
    val gestureBlocker: String?,
    val canChangeTap: Boolean,
    /** Pages the key can move to (every other page, folders included). */
    val moveTargets: List<PageTab>,
)

/** The stand-in action picker (until the ACTIONS picker is plugged in): no-form entries and apps. */
data class QuickPicker(
    val target: ActionPickTarget,
    val title: String,
    val query: String = "",
    val entries: List<ActionEntryView> = emptyList(),
    /** null while the installed apps load. */
    val apps: List<InstalledApp>? = null,
) {
    val visibleApps: List<InstalledApp> get() = filterApps(apps.orEmpty(), query)
    val visibleEntries: List<ActionEntryView>
        get() = entries.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
}

data class DeckEditorUiState(
    val loading: Boolean = true,
    /** Why the deck can't be edited (missing / invalid profile.json); the grid is hidden meanwhile. */
    val unavailable: String? = null,
    /** The file behind [unavailable], when there is one: the banner offers "Open profile.json". */
    val unavailablePath: String? = null,
    val deckName: String = "",
    val columns: Int = 0,
    val rows: Int = 0,
    /** Every page: visible pages first, then folders. */
    val pages: List<PageTab> = emptyList(),
    val selectedPageId: String? = null,
    /** The visible page whose tab is lit (a folder's root page while a folder is open). */
    val selectedTabId: String? = null,
    /** "Main › Tools" while a folder page is open, else empty. */
    val folderPath: List<String> = emptyList(),
    val toolbar: PageToolbar? = null,
    val cells: List<KeyCell> = emptyList(),
    val selectedKeyId: String? = null,
    /** An empty slot chosen as the place for a new key / folder. */
    val selectedSlot: Int? = null,
    val inspector: KeyInspector? = null,
    /** The last edit was refused or hit a conflict, or a short confirmation; user-facing. */
    val notice: EditorNotice? = null,
    val prompt: EditorPrompt? = null,
    val iconChooser: IconChooser? = null,
    /** Set while the action picker is open for [ActionPickTarget]. */
    val picking: ActionPickTarget? = null,
    val quickPicker: QuickPicker? = null,
    /** An edit is being saved; further edits queue behind it (renderer.ts `busy` refused them). */
    val busy: Boolean = false,
    /** "Steps…" is offered (the full action picker / steps editor is plugged in). */
    val canEditSteps: Boolean = false,
) {
    /** Visible pages (the tabs). */
    val tabs: List<PageTab> get() = pages.filterNot { it.hidden }
}

/** Intents of [DeckEditorScreen]. Implemented by [DeckEditorViewModel]; screenshots pass [None]. */
interface DeckEditorActions {
    fun reload() {}
    /** "Open profile.json": the active deck's file in the user's editor (D9). */
    fun openDeckFile() {}
    fun selectPage(pageId: String) {}
    fun leaveFolder() {}
    fun selectKey(keyId: String?) {}
    fun selectSlot(slot: Int?) {}
    fun dismissNotice() {}
    fun renameKey(keyId: String, label: String) {}
    fun setGlyph(keyId: String, glyph: String) {}
    fun setColour(keyId: String, colour: String?) {}
    fun removeKey(keyId: String) {}
    fun moveKey(keyId: String, toPageId: String) {}
    fun drop(keyId: String, target: DropTarget) {}
    fun openFolder(keyId: String) {}
    fun askNewPage() {}
    fun askRenamePage() {}
    fun askNewFolder() {}
    fun deleteCurrentPage() {}
    fun submitPrompt(text: String) {}
    fun cancelPrompt() {}
    fun openIconChooser(keyId: String) {}
    fun setIconQuery(query: String) {}
    fun chooseIcon(name: String?) {}
    fun closeIconChooser() {}
    /** "Add action or app…" on an empty slot. */
    fun onAddAction(pageId: String, slot: Int?) {}
    /** "Change…" (tap) and "Hold / 2×…" hooks: opens the action picker for [keyId]'s [gesture]. */
    fun onPickAction(keyId: String, gesture: KeyGesture) {}
    /** "Steps…": the multi-step editor for [keyId]'s [gesture] (needs an [ActionPickerHost]). */
    fun editSteps(keyId: String, gesture: KeyGesture) {}
    fun clearGesture(keyId: String, gesture: KeyGesture) {}
    fun setPickerQuery(query: String) {}
    fun pickEntry(entryId: String) {}
    fun pickApp(app: InstalledApp) {}
    fun closePicker() {}

    object None : DeckEditorActions
}

/**
 * The deck editor's state holder. Every write goes through [DeckEditorApi.apply]; the deck itself is
 * [DeckEditorApi.deck], so a save, a conflict reload or an outside edit all re-render the same way.
 * Key pictures load through [images] off the UI thread. The ACTIONS agent's picker plugs in through
 * [picking] / [applyPicked] / [closePicker]; until then [QuickPicker] lists the catalogue entries that
 * need no form plus the installed apps.
 */
class DeckEditorViewModel(
    private val editor: DeckEditorApi,
    private val catalog: ActionCatalog,
    private val apps: InstalledAppsApi,
    private val images: ImagesApi,
    private val platform: Platform,
    private val scope: CoroutineScope,
    /** The full action picker; null = the stand-in [QuickPicker]. */
    private val pickerHost: ActionPickerHost? = null,
) : DeckEditorActions {
    private data class Ui(
        val pageId: String? = null,
        val keyId: String? = null,
        val slot: Int? = null,
        val notice: EditorNotice? = null,
        val prompt: EditorPrompt? = null,
        val iconKeyId: String? = null,
        val iconQuery: String = "",
        val picking: ActionPickTarget? = null,
        val pickerQuery: String = "",
        val pickerApps: List<InstalledApp>? = null,
        /** Edits queued or being saved; they run one after another, in order. */
        val pendingSaves: Int = 0,
    )

    private val ui = MutableStateFlow(Ui())

    /** Source id → picture; null = could not be read (retried after the next change to the deck). */
    private val loadedImages = MutableStateFlow<Map<String, KeyImage?>>(emptyMap())
    private val requestedImages = mutableSetOf<String>()
    private var imagesDocument: DeckDocument? = null
    private var imagesDeckId: String? = null

    /** One save at a time, in the order the edits were made (a label committed by Enter, then a swatch click). */
    private val saveQueue = Mutex()

    private val catalogContext = object : CatalogContext {
        override val platform: Platform get() = this@DeckEditorViewModel.platform
    }

    val state: StateFlow<DeckEditorUiState> =
        combine(editor.deck, ui, loadedImages, ::uiState).stateIn(scope, SharingStarted.Eagerly, uiState(editor.deck.value, Ui(), emptyMap()))

    init {
        // Load the pictures of the page on screen (and of nothing else).
        combine(editor.deck, ui.map { it.pageId }.distinctUntilChanged()) { document, pageId -> document to pageId }
            .onEach { (document, pageId) ->
                if (document !== imagesDocument) forgetImages(document)
                requestImages(imageSources(document, pageId))
            }
            .launchIn(scope)
    }

    /** Loads the deck from disk (call when the screen is first shown; the Reload button). Pictures are read again. */
    fun load() {
        scope.launch {
            editor.reload()
            requestedImages.clear()
            loadedImages.value = emptyMap()
            requestImages(imageSources(editor.deck.value, ui.value.pageId))
        }
    }

    override fun reload() = load()

    /** Opens the active deck's file (off the UI thread, in the service); a failure shows in the banner. */
    override fun openDeckFile() {
        scope.launch {
            val result = editor.openDeckFile()
            if (result is OpenFileResult.Failed) showNotice(result.message, NoticeTone.Error)
        }
    }

    // ---- selection ------------------------------------------------------------------------

    override fun selectPage(pageId: String) {
        ui.update { it.copy(pageId = pageId, keyId = null, slot = null) }
    }

    override fun leaveFolder() {
        val config = config() ?: return
        val current = state.value.selectedPageId ?: return
        parentPageOf(config, current)?.let(::selectPage)
    }

    override fun selectKey(keyId: String?) {
        ui.update { it.copy(keyId = keyId, slot = null) }
    }

    override fun selectSlot(slot: Int?) {
        ui.update { it.copy(keyId = null, slot = slot) }
    }

    override fun dismissNotice() {
        ui.update { it.copy(notice = null) }
    }

    override fun openFolder(keyId: String) {
        val folder = config()?.pages?.flatMap { it.keys }?.firstOrNull { it.id == keyId }?.folder ?: return
        selectPage(folder)
    }

    // ---- key edits ------------------------------------------------------------------------

    override fun renameKey(keyId: String, label: String) {
        if (findKey(keyId)?.label == label) return
        save(ProfileEdit.RenameKey(keyId, label))
    }

    override fun setGlyph(keyId: String, glyph: String) {
        val next = glyph.trim()
        if ((findKey(keyId)?.glyph ?: "") == next) return
        save(ProfileEdit.SetKeyStyle(keyId, glyph = next.ifEmpty { KeyStyle.CLEAR }))
    }

    /** [colour] "#RRGGBB" or null to remove the key's colour. */
    override fun setColour(keyId: String, colour: String?) {
        if (findKey(keyId)?.background == colour) return
        save(ProfileEdit.SetKeyStyle(keyId, background = colour ?: KeyStyle.CLEAR))
    }

    /** A folder key removes its folder too (only when the folder holds nothing but Back keys). */
    override fun removeKey(keyId: String) {
        val key = findKey(keyId) ?: return
        save(if (key.folder != null) ProfileEdit.RemoveFolder(keyId) else ProfileEdit.RemoveKey(keyId))
    }

    override fun moveKey(keyId: String, toPageId: String) {
        val name = pageName(toPageId)
        save(ProfileEdit.MoveKey(keyId, toPageId), success = name?.let { "Moved to “$it”." })
    }

    override fun drop(keyId: String, target: DropTarget) {
        val current = state.value.selectedPageId ?: return
        val edit = dropEdit(keyId, target) ?: return
        val intoFolder = target.cell.folder != null
        val leavesPage = edit.toPageId != current
        val message = if (leavesPage) pageName(edit.toPageId)?.let { if (intoFolder) "Moved into “$it”." else "Moved to “$it”." } else null
        save(edit, keepPage = true, success = message)
    }

    // ---- pages and folders ------------------------------------------------------------------

    override fun askNewPage() {
        val config = config() ?: return
        openPrompt(
            EditorPrompt(
                EditorPrompt.Kind.NewPage, "New page", "Page ${config.pages.count { !it.hidden } + 1}",
                ProfileLimits.MAX_PAGE_NAME, "1–${ProfileLimits.MAX_PAGE_NAME} characters.", "Add page",
            ),
        )
    }

    override fun askRenamePage() {
        val pageId = state.value.selectedPageId ?: return
        val name = pageName(pageId) ?: return
        openPrompt(
            EditorPrompt(
                EditorPrompt.Kind.RenamePage(pageId), "Rename page", name,
                ProfileLimits.MAX_PAGE_NAME, "1–${ProfileLimits.MAX_PAGE_NAME} characters.", "Rename",
            ),
        )
    }

    override fun askNewFolder() {
        val current = state.value
        val pageId = current.selectedPageId ?: return
        val pageName = pageName(pageId) ?: return
        openPrompt(
            EditorPrompt(
                EditorPrompt.Kind.NewFolder(pageId, current.selectedSlot), "New folder", "Folder",
                ProfileLimits.MAX_PAGE_NAME,
                "1–${ProfileLimits.MAX_PAGE_NAME} characters. The folder key goes on “$pageName”; drag keys onto it to move them in.",
                "Add folder",
            ),
        )
    }

    override fun deleteCurrentPage() {
        val toolbar = state.value.toolbar ?: return
        val pageId = state.value.selectedPageId ?: return
        if (!toolbar.canDeletePage) {
            toolbar.deleteHint?.let { ui.update { s -> s.copy(notice = EditorNotice(it, NoticeTone.Warning)) } }
            return
        }
        val edit = if (toolbar.isFolder) toolbar.folderKeyId?.let(ProfileEdit::RemoveFolder) else ProfileEdit.RemovePage(pageId)
        val parent = config()?.let { parentPageOf(it, pageId) }
        edit?.let { save(it, afterApplied = { if (parent != null) selectPage(parent) }) }
    }

    override fun submitPrompt(text: String) {
        val prompt = ui.value.prompt ?: return
        val name = text.trim()
        if (name.isEmpty()) {
            ui.update { it.copy(prompt = prompt.copy(error = "Enter a name.")) }
            return
        }
        val edit = when (val kind = prompt.kind) {
            EditorPrompt.Kind.NewPage -> ProfileEdit.AddPage(name)
            is EditorPrompt.Kind.RenamePage -> if (name == pageName(kind.pageId)) return cancelPrompt() else ProfileEdit.RenamePage(kind.pageId, name)
            is EditorPrompt.Kind.NewFolder -> ProfileEdit.AddFolder(kind.pageId, name, kind.slot)
        }
        val success = if (prompt.kind is EditorPrompt.Kind.NewFolder) "Folder created. Add keys here; the phone shows a Back key in the first slot." else null
        save(edit, success = success, onRejected = { message -> ui.update { it.copy(prompt = it.prompt?.copy(error = message)) } })
    }

    override fun cancelPrompt() {
        ui.update { it.copy(prompt = null) }
    }

    private fun openPrompt(prompt: EditorPrompt) {
        ui.update { it.copy(prompt = prompt, iconKeyId = null, picking = null) }
    }

    // ---- icons ----------------------------------------------------------------------------

    override fun openIconChooser(keyId: String) {
        if (findKey(keyId) == null) return
        ui.update { it.copy(iconKeyId = keyId, iconQuery = "", keyId = keyId) }
    }

    override fun setIconQuery(query: String) {
        ui.update { it.copy(iconQuery = query) }
    }

    /** null = automatic (the icon derived from the action, or the app's picture). */
    override fun chooseIcon(name: String?) {
        val keyId = ui.value.iconKeyId ?: return
        closeIconChooser()
        val key = findKey(keyId) ?: return
        if (key.icon == name) return
        save(ProfileEdit.SetIcon(keyId, name))
    }

    override fun closeIconChooser() {
        ui.update { it.copy(iconKeyId = null, iconQuery = "") }
    }

    // ---- action picker seam ----------------------------------------------------------------

    override fun onAddAction(pageId: String, slot: Int?) = openPicker(ActionPickTarget.AddKey(pageId, slot))

    override fun onPickAction(keyId: String, gesture: KeyGesture) {
        val key = findKey(keyId) ?: return
        gestureBlocker(key, gesture)?.let { message ->
            ui.update { it.copy(notice = EditorNotice(message, NoticeTone.Warning)) }
            return
        }
        openPicker(ActionPickTarget.KeyAction(keyId, gesture))
    }

    override fun editSteps(keyId: String, gesture: KeyGesture) {
        val host = pickerHost ?: return
        val key = findKey(keyId) ?: return
        gestureBlocker(key, gesture)?.let { message ->
            ui.update { it.copy(notice = EditorNotice(message, NoticeTone.Warning)) }
            return
        }
        host.editSteps(keyId, gesture)
    }

    /** An edit saved elsewhere (the action picker, the steps editor): select what changed and say so. */
    fun showSaved(pageId: String?, keyId: String?, message: String?) {
        ui.update {
            it.copy(
                pageId = pageId ?: it.pageId,
                keyId = keyId ?: it.keyId,
                slot = if (keyId != null) null else it.slot,
                notice = message?.let { text -> EditorNotice(text, NoticeTone.Info) },
            )
        }
    }

    /** A message from elsewhere (a conflict, a refusal) shown in the editor's banner. */
    fun showNotice(message: String, tone: NoticeTone) {
        ui.update { it.copy(notice = EditorNotice(message, tone)) }
    }

    override fun clearGesture(keyId: String, gesture: KeyGesture) {
        if (gesture == KeyGesture.Tap) return
        save(ProfileEdit.ClearGestureAction(keyId, gesture))
    }

    /** Saves what the picker chose for [target] and closes the picker. Used by every picker. */
    fun applyPicked(target: ActionPickTarget, result: PickResult) {
        val edit = pickEdit(target, result)
        if (edit == null) {
            ui.update { it.copy(notice = EditorNotice("That can't be used here; choose an action.", NoticeTone.Warning)) }
            return
        }
        save(edit, afterApplied = { closePicker() })
    }

    override fun setPickerQuery(query: String) {
        ui.update { it.copy(pickerQuery = query) }
    }

    override fun pickEntry(entryId: String) {
        val target = ui.value.picking ?: return
        when (val built = catalog.build(entryId, ActionParams(), catalogContext)) {
            is CatalogBuild.Built -> applyPicked(target, PickResult.Key(built.key))
            is CatalogBuild.Refused -> ui.update { it.copy(notice = EditorNotice(built.message, NoticeTone.Warning)) }
        }
    }

    override fun pickApp(app: InstalledApp) {
        val target = ui.value.picking ?: return
        applyPicked(target, PickResult.App(AppChoice(app.name, app.path)))
    }

    override fun closePicker() {
        ui.update { it.copy(picking = null, pickerQuery = "") }
    }

    private fun openPicker(target: ActionPickTarget) {
        pickerHost?.let { host ->
            val key = (target as? ActionPickTarget.KeyAction)?.let { findKey(it.keyId) }
            host.pick(target, key?.label.orEmpty(), opensApp(key?.action))
            return
        }
        ui.update { it.copy(picking = target, pickerQuery = "", iconKeyId = null, prompt = null) }
        if (ui.value.pickerApps == null) {
            scope.launch {
                val list = runCatching { apps.list() }.getOrDefault(emptyList())
                ui.update { it.copy(pickerApps = list) }
            }
        }
    }

    // ---- saving ---------------------------------------------------------------------------

    /** Applies [edit]; on success selects what the edit points at, else shows why not. */
    fun apply(edit: ProfileEdit) = save(edit)

    private fun save(
        edit: ProfileEdit,
        keepPage: Boolean = false,
        success: String? = null,
        afterApplied: () -> Unit = {},
        onRejected: ((String) -> Unit)? = null,
    ) {
        ui.update { it.copy(pendingSaves = it.pendingSaves + 1) }
        scope.launch {
            val result = try {
                saveQueue.withLock { editor.apply(edit) }
            } finally {
                ui.update { it.copy(pendingSaves = it.pendingSaves - 1) }
            }
            when (result) {
                is EditResult.Applied -> {
                    ui.update {
                        it.copy(
                            pageId = if (keepPage) it.pageId else result.pageId ?: it.pageId,
                            keyId = result.keyId,
                            slot = null,
                            prompt = null,
                            notice = success?.let { message -> EditorNotice(message, NoticeTone.Info) },
                        )
                    }
                    afterApplied()
                }
                is EditResult.Rejected ->
                    if (onRejected != null) onRejected(result.message) else ui.update { it.copy(notice = EditorNotice(result.message, NoticeTone.Warning)) }
                is EditResult.Conflict -> ui.update { it.copy(prompt = null, notice = EditorNotice(result.message, NoticeTone.Error)) }
            }
        }
    }

    // ---- images ---------------------------------------------------------------------------

    private fun imageSources(document: DeckDocument, pageId: String?): List<ImageSource> {
        val config = (document as? DeckDocument.Ready)?.config ?: return emptyList()
        val page = config.pages.firstOrNull { it.id == (pageId ?: firstPageId(config)) } ?: return emptyList()
        return page.keys.filter { it.icon == null }.mapNotNull(images::sourceFor).distinctBy { it.id }
    }

    /** Another deck: start over. The same deck changed: retry the pictures that failed (an app installed since, …). */
    private fun forgetImages(document: DeckDocument) {
        imagesDocument = document
        val deckId = (document as? DeckDocument.Ready)?.deckId ?: return
        if (deckId != imagesDeckId) {
            imagesDeckId = deckId
            requestedImages.clear()
            loadedImages.value = emptyMap()
            return
        }
        val failed = loadedImages.value.filterValues { it == null }.keys
        if (failed.isEmpty()) return
        requestedImages.removeAll(failed)
        loadedImages.update { it - failed }
    }

    private fun requestImages(sources: List<ImageSource>) {
        for (source in sources) {
            if (!requestedImages.add(source.id)) continue
            scope.launch {
                val image = runCatching { images.load(source) }.getOrNull()
                loadedImages.update { it + (source.id to image) }
            }
        }
    }

    private fun imageFor(key: ConfigKey, loaded: Map<String, KeyImage?>): KeyImage? {
        if (key.icon != null) return null // a chosen icon replaces the picture (setIcon writes image: null)
        return images.sourceFor(key)?.let { loaded[it.id] }
    }

    // ---- state ----------------------------------------------------------------------------

    private fun config(): ProfileConfig? = (editor.deck.value as? DeckDocument.Ready)?.config

    private fun findKey(keyId: String): ConfigKey? = config()?.pages?.firstNotNullOfOrNull { page -> page.keys.firstOrNull { it.id == keyId } }

    private fun pageName(pageId: String): String? = config()?.pages?.firstOrNull { it.id == pageId }?.name

    private fun firstPageId(config: ProfileConfig): String? = pageTabs(config).firstOrNull()?.id

    private fun uiState(document: DeckDocument, selected: Ui, loaded: Map<String, KeyImage?>): DeckEditorUiState = when (document) {
        DeckDocument.Loading -> DeckEditorUiState(loading = true)
        is DeckDocument.Unavailable ->
            DeckEditorUiState(loading = false, unavailable = document.message, unavailablePath = document.path?.toString(), notice = selected.notice)
        is DeckDocument.Ready -> readyState(document.config, selected, loaded)
    }

    private fun readyState(config: ProfileConfig, selected: Ui, loaded: Map<String, KeyImage?>): DeckEditorUiState {
        val tabs = pageTabs(config)
        val pageId = selected.pageId?.takeIf { id -> tabs.any { it.id == id } } ?: firstPageId(config)
        val cells = pageId?.let { id -> keyCells(config, id, platform) { imageFor(it, loaded) } }.orEmpty()
        val keyId = selected.keyId?.takeIf { id -> cells.any { it.keyId == id } }
        val folder = pageId != null && config.pages.first { it.id == pageId }.hidden
        return DeckEditorUiState(
            loading = false,
            deckName = config.name,
            columns = config.columns,
            rows = config.rows,
            pages = tabs,
            selectedPageId = pageId,
            selectedTabId = pageId?.let { rootPageOf(config, it) },
            folderPath = if (folder && pageId != null) folderPath(config, pageId) else emptyList(),
            toolbar = pageId?.let { pageToolbar(config, it) },
            cells = cells,
            selectedKeyId = keyId,
            selectedSlot = selected.slot?.takeIf { slot -> cells.any { it.slot == slot && it.keyId == null } },
            inspector = keyId?.let { inspector(config, it, tabs, pageId) },
            notice = selected.notice,
            prompt = selected.prompt,
            iconChooser = selected.iconKeyId?.let { iconChooser(config, it, selected.iconQuery) },
            picking = selected.picking,
            quickPicker = selected.picking?.let { quickPicker(config, it, selected) },
            busy = selected.pendingSaves > 0,
            canEditSteps = pickerHost != null,
        )
    }

    private fun inspector(config: ProfileConfig, keyId: String, tabs: List<PageTab>, pageId: String?): KeyInspector? {
        val key = config.pages.firstNotNullOfOrNull { page -> page.keys.firstOrNull { it.id == keyId } } ?: return null
        val navigation = navigationKind(key)
        val gestures = buildList {
            key.action?.let { add(gestureLine(KeyGesture.Tap, it)) }
            key.holdAction?.let { add(gestureLine(KeyGesture.Hold, it)) }
            key.doubleAction?.let { add(gestureLine(KeyGesture.Double, it)) }
        }
        return KeyInspector(
            keyId = key.id,
            label = key.label,
            kind = navigation ?: when {
                key.toggle != null -> "Switches on and off"
                key.live != null -> "Shows live data"
                singleOpenApp(key.action, platform) != null -> "Opens an app"
                else -> "Action"
            },
            icon = keyIcon(key, platform),
            iconIsCustom = key.icon != null,
            glyph = key.glyph,
            background = key.background,
            folderPageId = key.folder,
            isNavigation = navigation != null,
            gestures = gestures,
            gestureBlocker = gestureBlocker(key, KeyGesture.Hold),
            canChangeTap = gestureBlocker(key, KeyGesture.Tap) == null,
            moveTargets = tabs.filter { it.id != pageId && it.id != key.folder },
        )
    }

    private fun gestureLine(gesture: KeyGesture, action: JsonObject): GestureLine {
        val summary = runCatching { catalog.describe(action, platform) }.getOrNull()
        return GestureLine(gesture, summary?.title ?: "Custom action", summary?.detail)
    }

    private fun iconChooser(config: ProfileConfig, keyId: String, query: String): IconChooser? {
        val key = config.pages.firstNotNullOfOrNull { page -> page.keys.firstOrNull { it.id == keyId } } ?: return null
        val pictured = key.image != null || singleOpenApp(key.action, platform) != null
        return IconChooser(
            keyId = keyId,
            title = "Icon for “${key.label.ifBlank { key.id }}”",
            query = query,
            names = iconChoices(query),
            selected = key.icon,
            note = if (pictured) {
                "Choosing an icon replaces this key’s picture. Automatic brings the picture back."
            } else {
                "Automatic picks an icon from the key’s action."
            },
        )
    }

    private fun quickPicker(config: ProfileConfig, target: ActionPickTarget, selected: Ui): QuickPicker {
        val label = (target as? ActionPickTarget.KeyAction)?.let { t -> config.pages.firstNotNullOfOrNull { p -> p.keys.firstOrNull { it.id == t.keyId } }?.label }
        val entries = catalog.view(platform).categories.flatMap { it.entries }
            .filter { it.available && it.form in NO_FORM }
        val appsAllowed = target !is ActionPickTarget.KeyAction || target.gesture == KeyGesture.Tap
        return QuickPicker(
            target = target,
            title = pickerTitle(target, label),
            query = selected.pickerQuery,
            entries = entries,
            apps = if (appsAllowed) selected.pickerApps else emptyList(),
        )
    }

    private companion object {
        /** Entries the stand-in picker can build without asking anything (the full picker has forms). */
        val NO_FORM = setOf(ActionForm.None, ActionForm.Media)
    }
}
