package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.catalog.CatalogContext
import dev.youdroid.mobideck.desktop.server.catalog.PickedPath
import dev.youdroid.mobideck.desktop.server.catalog.PickedPaths
import dev.youdroid.mobideck.desktop.server.catalog.StepRequest
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.snippetTemplates
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.EditResult

/** What the editor hears from the picker and the steps editor (to select the key and show a note). */
sealed interface KeyActionsEvent {
    /** An edit was saved; [message] is worth telling ("That page was full, so …"). */
    data class Saved(val pageId: String?, val keyId: String?, val message: String? = null) : KeyActionsEvent

    /** profile.json changed on disk; the change was not applied. */
    data class Conflict(val message: String) : KeyActionsEvent
}

/** Where a step chosen in the picker goes (the open multi-step editor). Null = added, else why not. */
fun interface StepSink {
    suspend fun addStep(request: StepRequest): String?
}

/**
 * The catalogue's view of this app: picked paths only from our own dialog ([PickedPaths]), apps only
 * from our own scan ([InstalledAppsApi.find]), no peers until the relay lands (phase 4).
 */
class AppCatalogContext(
    override val platform: Platform,
    private val pickedPaths: PickedPaths,
    private val apps: InstalledAppsApi,
) : CatalogContext {
    override fun findPickedPath(path: String): PickedPath? = pickedPaths.find(path)

    override fun findApp(path: String): InstalledApp? = apps.find(path)
}

internal val DeckDocument.readyConfig: ProfileConfig? get() = (this as? DeckDocument.Ready)?.config

internal fun snippetChoices(config: ProfileConfig?): List<SnippetChoice> =
    snippetTemplates(config?.snippets).map { SnippetChoice(it.id, it.name) }

/** The editor event for an edit result: saved (with [fullPageNote] when the key went elsewhere), conflict, or null when refused. */
internal fun eventFor(result: EditResult, fullPageNote: String?): KeyActionsEvent? = when (result) {
    is EditResult.Applied -> KeyActionsEvent.Saved(result.pageId, result.keyId, fullPageNote)
    is EditResult.Conflict -> KeyActionsEvent.Conflict(result.message)
    is EditResult.Rejected -> null
}

/** A docked panel (picker, steps editor, gestures) was open when the active deck changed. */
internal const val PANEL_CLOSED_ON_SWITCH = "The active deck changed, so the open panel was closed. Nothing was saved."
