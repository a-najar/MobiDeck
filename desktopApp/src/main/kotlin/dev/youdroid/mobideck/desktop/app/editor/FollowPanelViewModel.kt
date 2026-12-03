package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.FollowApps
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.follow.FollowAppsConfig
import dev.youdroid.mobideck.desktop.server.follow.FollowLimits
import dev.youdroid.mobideck.desktop.server.follow.followAppsOf
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A choice of the "Other apps" list; [pageId] null = stay on the current page. */
data class FollowPageOption(val pageId: String?, val label: String)

/** What the Follow panel says; [message] is user-facing. */
data class FollowNotice(val message: String, val error: Boolean)

data class FollowUiState(
    /** False while the deck can't be edited (the editor shows why). */
    val available: Boolean = false,
    val expanded: Boolean = false,
    val enabled: Boolean = true,
    val pageId: String? = null,
    val pageName: String = "",
    /** Apps that bring up this page, as written in profile.json. */
    val matches: List<String> = emptyList(),
    val defaultPageId: String? = null,
    val options: List<FollowPageOption> = emptyList(),
    val draft: String = "",
    /** Installed apps matching [draft] (not yet on this page). */
    val suggestions: List<String> = emptyList(),
    val notice: FollowNotice? = null,
    val busy: Boolean = false,
) {
    /** The collapsed line: "Safari, Arc bring up this page" / "No app brings up this page". */
    val summary: String
        get() = when {
            !enabled -> "Off: the phone stays on the page you pick"
            matches.isEmpty() -> "No app brings up “$pageName” yet"
            else -> "${matches.joinToString(", ")} ${if (matches.size == 1) "brings" else "bring"} up “$pageName”"
        }

    val canAdd: Boolean get() = available && enabled && !busy && draft.isNotBlank()
}

/**
 * Follow the app in front (folders.ts follow row): which apps bring up the page open in the deck
 * editor ([selectedPage]), whether following is on, and the page for every other app. Edits go
 * through [DeckEditorApi] (`SetFollowApp` / `RemoveFollowApp` / `SetFollowApps`); installed app names
 * are offered as suggestions, but a bundle id or exe name typed by hand works too.
 */
class FollowPanelViewModel(
    private val editor: DeckEditorApi,
    private val apps: InstalledAppsApi,
    selectedPage: Flow<String?>,
    private val scope: CoroutineScope,
) {
    private val local = MutableStateFlow(Local())
    private var appNames: List<String>? = null

    private data class Local(
        val expanded: Boolean = false,
        val draft: String = "",
        val suggestions: List<String> = emptyList(),
        val notice: FollowNotice? = null,
        val busy: Boolean = false,
    )

    val state: StateFlow<FollowUiState> = combine(editor.deck, selectedPage, local) { deck, pageId, local -> present(deck, pageId, local) }
        .stateIn(scope, SharingStarted.Eagerly, FollowUiState())

    fun toggleExpanded() {
        local.value = local.value.copy(expanded = !local.value.expanded, notice = null)
        if (local.value.expanded) loadApps()
    }

    fun setDraft(text: String) {
        val draft = text.take(FollowLimits.MAX_MATCH)
        local.value = local.value.copy(draft = draft, suggestions = suggest(draft))
    }

    /** Adds the typed app (an installed app's own spelling when it matches one). */
    fun addDraft() {
        val text = local.value.draft.trim()
        if (text.isEmpty()) return
        addApp(appNames?.firstOrNull { it.equals(text, ignoreCase = true) } ?: text)
    }

    fun addApp(name: String) {
        val current = state.value
        val pageId = current.pageId ?: return
        edit(ProfileEdit.SetFollowApp(pageId, name)) {
            local.value = local.value.copy(draft = "", suggestions = emptyList())
            "“$name” now brings up “${current.pageName}” on your phone."
        }
    }

    fun removeApp(match: String) = edit(ProfileEdit.RemoveFollowApp(match)) { null }

    fun setEnabled(on: Boolean) = edit(ProfileEdit.SetFollowApps(enabled = on)) { null }

    /** [pageId] null = stay on the current page. */
    fun setDefaultPage(pageId: String?) = edit(ProfileEdit.SetFollowApps(defaultPage = pageId ?: FollowApps.NO_DEFAULT)) { null }

    fun dismissNotice() {
        local.value = local.value.copy(notice = null)
    }

    /** Builds the panel from the deck and the editor's page. PURE. */
    private fun present(deck: DeckDocument, pageId: String?, l: Local): FollowUiState {
        val ready = deck as? DeckDocument.Ready
        val page = ready?.config?.pages?.firstOrNull { it.id == pageId }
        if (ready == null || page == null) return FollowUiState(expanded = l.expanded, notice = l.notice, busy = l.busy)
        val follow = followAppsOf(ready.config) ?: FollowAppsConfig()
        return FollowUiState(
            available = true,
            expanded = l.expanded,
            enabled = follow.enabled,
            pageId = page.id,
            pageName = page.name,
            matches = follow.apps.filter { it.page == page.id }.map { it.match },
            defaultPageId = follow.defaultPage,
            options = listOf(FollowPageOption(null, "stay on the current page")) +
                ready.config.pages.map { FollowPageOption(it.id, if (it.hidden) "${it.name} (folder)" else it.name) },
            draft = l.draft,
            suggestions = l.suggestions,
            notice = l.notice,
            busy = l.busy,
        )
    }

    private fun loadApps() {
        if (appNames != null) return
        scope.launch {
            val names = runCatching { apps.list() }.getOrDefault(emptyList()).map { it.name }.distinct()
            appNames = names
            local.value = local.value.copy(suggestions = suggest(local.value.draft))
        }
    }

    private fun suggest(draft: String): List<String> {
        val text = draft.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return emptyList()
        val taken = state.value.matches.map { it.lowercase(Locale.ROOT) }.toSet()
        return appNames.orEmpty()
            .filter { text in it.lowercase(Locale.ROOT) && it.lowercase(Locale.ROOT) !in taken }
            .sortedBy { !it.lowercase(Locale.ROOT).startsWith(text) }
            .take(MAX_SUGGESTIONS)
    }

    /** One edit at a time; [onApplied] may return a confirmation. */
    private fun edit(edit: ProfileEdit, onApplied: () -> String?) {
        if (local.value.busy || !state.value.available) return
        local.value = local.value.copy(busy = true, notice = null)
        scope.launch {
            var notice: FollowNotice? = FollowNotice(SAVE_FAILED, error = true)
            try {
                notice = when (val result = editor.apply(edit)) {
                    is EditResult.Applied -> onApplied()?.let { FollowNotice(it, error = false) }
                    is EditResult.Rejected -> FollowNotice(result.message, error = true)
                    is EditResult.Conflict -> FollowNotice(result.message, error = true)
                }
            } catch (e: CancellationException) {
                notice = null
                throw e
            } catch (_: Exception) {
                // Anything the editor does not map to a result: say so, and never stay busy.
            } finally {
                local.value = local.value.copy(busy = false, notice = notice)
            }
        }
    }

    companion object {
        const val MAX_SUGGESTIONS = 6
        const val SAVE_FAILED = "Could not save the deck. Try again, or open profile.json to check it."

    }
}
