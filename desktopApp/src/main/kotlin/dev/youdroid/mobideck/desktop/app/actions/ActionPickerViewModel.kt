package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalogView
import dev.youdroid.mobideck.desktop.server.catalog.CatalogBuild
import dev.youdroid.mobideck.desktop.server.catalog.CatalogContext
import dev.youdroid.mobideck.desktop.server.catalog.PickedPaths
import dev.youdroid.mobideck.desktop.server.catalog.ShortcutText
import dev.youdroid.mobideck.desktop.server.catalog.StepRequest
import dev.youdroid.mobideck.desktop.server.catalog.StepsBuild
import dev.youdroid.mobideck.desktop.server.editor.AppChoice
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditGuard
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ActionPickerUiState(
    /** Null = closed. */
    val target: PickTarget? = null,
    val title: String = "",
    val tab: PickerTab = PickerTab.Apps,
    val platform: Platform = Platform.Unsupported,
    val appQuery: String = "",
    /** Null while the first scan runs. */
    val apps: List<InstalledApp>? = null,
    val shownApps: List<InstalledApp> = emptyList(),
    val appsStatus: String = "",
    val actionQuery: String = "",
    val groups: List<ActionGroup> = emptyList(),
    /** The entry form, after choosing an action; null shows the list. */
    val form: ActionFormUi? = null,
    val submitLabel: String = "Add",
    /** Why the last choice could not be saved; user-facing. */
    val error: String? = null,
    val busy: Boolean = false,
    val labelLimit: Int = 24,
) {
    val open: Boolean get() = target != null
}

/**
 * The action picker (Apps / Actions tabs, the entry forms). It never builds an action: the catalogue
 * does, from the entry id and the form's parameters, and every save goes through [DeckEditorApi].
 * Reference: the picker of desktop-companion/app/renderer/renderer.ts and deck-service.ts.
 */
class ActionPickerViewModel(
    private val editor: DeckEditorApi,
    private val catalog: ActionCatalog,
    private val apps: InstalledAppsApi,
    private val platform: Platform,
    private val scope: CoroutineScope,
    private val pathChooser: PathChooser,
    private val pickedPaths: PickedPaths = PickedPaths(),
    /** The open multi-step editor, for [PickTarget.Step]. */
    private val steps: StepSink = StepSink { "The steps editor is closed." },
    /** "Multiple steps…" when adding a key: opens the steps editor for a new key. */
    private val openNewSteps: (pageId: String, slot: Int?) -> Unit = { _, _ -> },
    private val onEvent: (KeyActionsEvent) -> Unit = {},
) {
    private val view: ActionCatalogView = catalog.view(platform)
    private val context: CatalogContext = AppCatalogContext(platform, pickedPaths, apps)
    private val mutableState = MutableStateFlow(ActionPickerUiState(platform = platform, labelLimit = view.limits.label))
    val state: StateFlow<ActionPickerUiState> = mutableState.asStateFlow()

    /** The deck the picker was opened on: a save after a deck switch is refused, never written into the other deck. */
    private var guard: EditGuard? = null

    init {
        // The picker is docked, not modal: a deck switch (from a phone, Settings › Decks) closes it.
        editor.deck.onEach(::closeIfDeckSwitched).launchIn(scope)
    }

    fun open(target: PickTarget, tab: PickerTab = mutableState.value.tab) {
        guard = EditGuard.of(editor.deck.value)
        mutableState.update {
            it.copy(
                target = target,
                title = ActionPickerPresenter.title(target),
                submitLabel = ActionPickerPresenter.submitLabel(target),
                appQuery = "",
                actionQuery = "",
                form = null,
                error = null,
                busy = false,
            ).withApps(it.apps).withGroups(target, "")
        }
        selectTab(tab)
    }

    fun close() = mutableState.update { it.copy(target = null, form = null, error = null, busy = false) }

    fun selectTab(tab: PickerTab) {
        mutableState.update { it.copy(tab = tab, form = null, error = null) }
        if (tab == PickerTab.Apps && mutableState.value.apps == null) loadApps(refresh = false)
    }

    fun refreshApps() {
        mutableState.update { it.copy(apps = null).withApps(null) }
        loadApps(refresh = true)
    }

    fun setAppQuery(query: String) = mutableState.update { it.copy(appQuery = query).withApps(it.apps) }

    fun setActionQuery(query: String) = mutableState.update { it.copy(actionQuery = query).withGroups(it.target, query) }

    // ---- apps ----

    fun chooseApp(app: InstalledApp) {
        if (mutableState.value.busy) return
        val target = mutableState.value.target ?: return
        launchBusy {
            when (target) {
                PickTarget.Step -> steps.addStep(StepRequest.App(app.path))?.let(::fail) ?: close()
                is PickTarget.Gesture -> saveGesture(target, StepRequest.App(app.path))
                is PickTarget.Change -> save(ProfileEdit.SetApp(target.keyId, AppChoice(app.name, app.path)), fullPageNote = null)
                is PickTarget.AddKey -> save(
                    ProfileEdit.AddApp(target.pageId, AppChoice(app.name, app.path), target.slot),
                    fullPageNote = "That page was full, so ${app.name} went on a new page.".takeIf { target.slot == null },
                    pageId = target.pageId,
                )
            }
        }
    }

    // ---- actions ----

    fun chooseEntry(entryId: String) {
        if (mutableState.value.busy) return
        val target = mutableState.value.target ?: return
        if (entryId == ActionPickerPresenter.SEQUENCE_ENTRY_ID && target is PickTarget.AddKey) {
            close()
            openNewSteps(target.pageId, target.slot)
            return
        }
        val entry = view.categories.flatMap { it.entries }.firstOrNull { it.id == entryId && it.available } ?: return
        val config = editor.deck.value.readyConfig
        val form = ActionFormUi(
            entry = entry,
            players = if (platform == Platform.Mac) view.players else emptyList(),
            snippets = snippetChoices(config),
            clipMax = CLIP_ITEMS,
        )
        mutableState.update { it.copy(form = form.suggested(), error = null) }
    }

    fun backToList() = mutableState.update { it.copy(form = null, error = null) }

    fun setLabel(label: String) = updateForm { it.copy(label = label.take(view.limits.label), labelEdited = label.isNotBlank()) }

    fun setText(text: String) = updateForm { it.copy(text = text.take(view.limits.text)).suggested() }

    fun setUrl(url: String) = updateForm { it.copy(url = url.take(view.limits.url)).suggested() }

    fun setCommand(command: String) = updateForm { it.copy(command = command.take(view.limits.command)).suggested() }

    fun setPlayer(player: String?) = updateForm { it.copy(player = player) }

    fun setSnippet(id: String) = updateForm { it.copy(snippet = id).suggested() }

    fun setClip(clip: String) = updateForm { it.copy(clip = clip.filter(Char::isDigit).take(2)).suggested() }

    /** A key press in the shortcut box. */
    fun recordKey(press: ShortcutRecorder.KeyPress) = updateForm { form ->
        when (val result = ShortcutRecorder.record(press, platform)) {
            is ShortcutRecorder.Result.Pending -> form.copy(pendingKeys = if (result.keys.isEmpty()) null else "${ShortcutText.format(result.keys, platform)}…")
            is ShortcutRecorder.Result.Unsupported -> form.copy(recorderMessage = result.message, pendingKeys = null)
            is ShortcutRecorder.Result.Done -> form.copy(keys = result.keys, pendingKeys = null, recorderMessage = null).suggested()
        }
    }

    fun clearShortcut() = updateForm { it.copy(keys = null, pendingKeys = null, recorderMessage = null).suggested() }

    /** Opens the native dialog; only a path it returns can be used (remembered in the allow-list). */
    fun choosePath(kind: PathKind) {
        scope.launch {
            val picked = pathChooser.choose(kind) ?: return@launch
            pickedPaths.remember(picked)
            updateForm { it.copy(picked = picked).suggested() }
            mutableState.update { it.copy(error = null) }
        }
    }

    fun submit() {
        val current = mutableState.value
        val target = current.target ?: return
        val form = current.form ?: return
        if (current.busy) return
        ActionPickerPresenter.missing(form)?.let { return fail(it) }
        val entryId = form.entry.id
        val params = ActionPickerPresenter.params(form)
        launchBusy {
            when (target) {
                PickTarget.Step -> steps.addStep(StepRequest.Entry(entryId, params))?.let(::fail) ?: close()
                is PickTarget.Gesture -> saveGesture(target, StepRequest.Entry(entryId, params))
                is PickTarget.Change -> when (val built = catalog.build(entryId, params, context)) {
                    is CatalogBuild.Refused -> fail(built.message)
                    is CatalogBuild.Built -> save(ProfileEdit.ReplaceAction(target.keyId, built.key), fullPageNote = null)
                }
                is PickTarget.AddKey -> when (val built = catalog.build(entryId, params, context)) {
                    is CatalogBuild.Refused -> fail(built.message)
                    is CatalogBuild.Built -> save(
                        ProfileEdit.AddKey(target.pageId, built.key, target.slot),
                        fullPageNote = "That page was full, so the key went on a new page.".takeIf { target.slot == null },
                        pageId = target.pageId,
                    )
                }
            }
        }
    }

    // ---- saving ----

    /** A hold / double-tap gets exactly the one step (multi-step.ts: a single step stays a plain action). */
    private suspend fun saveGesture(target: PickTarget.Gesture, step: StepRequest) {
        val config = editor.deck.value.readyConfig ?: return fail("The deck is not loaded yet.")
        when (val built = catalog.assembleSteps(config, target.keyId, target.gesture, listOf(step), 0, context)) {
            is StepsBuild.Refused -> fail(built.message)
            is StepsBuild.Built -> save(ProfileEdit.SetGestureAction(target.keyId, target.gesture, built.action), fullPageNote = null)
        }
    }

    private suspend fun save(edit: ProfileEdit, fullPageNote: String?, pageId: String? = null) {
        val result = editor.apply(edit, guard)
        if (result is EditResult.Rejected) return fail(result.message)
        close()
        val note = fullPageNote?.takeIf { result is EditResult.Applied && result.pageId != null && result.pageId != pageId }
        eventFor(result, note)?.let(onEvent)
    }

    private fun launchBusy(block: suspend () -> Unit) {
        mutableState.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                block()
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    private fun closeIfDeckSwitched(document: DeckDocument) {
        val opened = guard ?: return
        val current = document as? DeckDocument.Ready ?: return
        val now = mutableState.value
        if (now.target == null || now.busy || current.deckId == opened.deckId) return
        close()
        onEvent(KeyActionsEvent.Conflict(PANEL_CLOSED_ON_SWITCH))
    }

    private fun loadApps(refresh: Boolean) {
        scope.launch {
            val list = try {
                apps.list(refresh)
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                emptyList<InstalledApp>().also { fail("Could not list the installed apps: ${e.message ?: e::class.simpleName}") }
            }
            mutableState.update { it.copy(apps = list).withApps(list) }
        }
    }

    private fun fail(message: String) = mutableState.update { it.copy(error = message) }

    private fun updateForm(change: (ActionFormUi) -> ActionFormUi) = mutableState.update { state -> state.form?.let { state.copy(form = change(it)) } ?: state }

    private fun ActionFormUi.suggested(): ActionFormUi =
        if (labelEdited) this else copy(label = ActionPickerPresenter.fitLabel(ActionPickerPresenter.suggestLabel(this, platform), view.limits.label))

    private fun ActionPickerUiState.withApps(list: List<InstalledApp>?): ActionPickerUiState {
        val shown = ActionPickerPresenter.filterApps(list.orEmpty(), appQuery)
        return copy(shownApps = shown, appsStatus = ActionPickerPresenter.appsStatus(list, shown.size))
    }

    private fun ActionPickerUiState.withGroups(target: PickTarget?, query: String): ActionPickerUiState =
        copy(groups = ActionPickerPresenter.groups(view, query, target))

    private companion object {
        const val CLIP_ITEMS = 20
    }
}
