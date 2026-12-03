package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.StructuralActionValidator
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.desktop.FileOpener
import dev.youdroid.mobideck.desktop.server.desktop.OpenFileResult
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditGuard
import dev.youdroid.mobideck.desktop.server.editor.EditOutcome
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdits
import dev.youdroid.mobideck.desktop.server.editor.guardConflict
import java.nio.file.Path
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * In-memory [DeckEditorApi] with the real edit rules ([ProfileEdits]): view-model tests read [deck]
 * and the recorded [edits]. [conflictNext] makes the next apply answer [EditResult.Conflict].
 */
class FakeDeckEditorApi(
    profile: JsonObject? = Json.parseToJsonElement(SAMPLE_PROFILE) as JsonObject,
    private val platform: Platform = Platform.Mac,
    private val validator: ActionValidator = StructuralActionValidator,
) : DeckEditorApi {
    override val deck = MutableStateFlow(profile?.let(::document) ?: DeckDocument.Unavailable("profile.json does not exist yet."))

    val edits = mutableListOf<ProfileEdit>()

    /** The guard each [apply] got, in order (null = unguarded). */
    val guards = mutableListOf<EditGuard?>()
    var reloads = 0
        private set
    var conflictNext = false

    /** Thrown by the next [apply] (a store or listener failure the editor does not map to a result). */
    var throwNext: Exception? = null

    /** How often "Open profile.json" was asked for, and what it answers. */
    var opens = 0
        private set
    var openAnswer: OpenFileResult = OpenFileResult.Opened

    override suspend fun reload() {
        reloads++
    }

    override suspend fun openDeckFile(): OpenFileResult {
        opens++
        return openAnswer
    }

    /** A deck switch (or an outside edit when [deckId] stays): [deck] now shows [json] as deck [deckId]. */
    fun replace(json: JsonObject, deckId: String = DeckDocument.DEFAULT_DECK_ID) {
        deck.value = document(json, deckId)
    }

    override suspend fun apply(edit: ProfileEdit, guard: EditGuard?): EditResult {
        edits += edit
        guards += guard
        throwNext?.let {
            throwNext = null
            throw it
        }
        if (conflictNext) {
            conflictNext = false
            return EditResult.Conflict("profile.json changed on disk — reloaded. Your last change was not applied; try it again.")
        }
        val ready = deck.value as? DeckDocument.Ready ?: return EditResult.Rejected("The deck is not loaded yet.")
        guardConflict(guard, ready)?.let { return EditResult.Conflict(it) }
        return when (val outcome = ProfileEdits.apply(ready.profile, edit, platform, validator)) {
            is EditOutcome.Failed -> EditResult.Rejected(outcome.message)
            is EditOutcome.Ok -> {
                deck.value = DeckDocument.Ready(outcome.profile, outcome.config, ready.deckId)
                EditResult.Applied(outcome.config, outcome.pageId, outcome.keyId)
            }
        }
    }

    private fun document(json: JsonObject, deckId: String = DeckDocument.DEFAULT_DECK_ID): DeckDocument = when (val result = validateProfileConfig(json, validator)) {
        is ConfigResult.Ok -> DeckDocument.Ready(json, result.config, deckId)
        is ConfigResult.Invalid -> DeckDocument.Unavailable(result.errors.joinToString("\n") { "${it.path}: ${it.message}" })
    }

    companion object {
        /** A small 4×2 deck with a folder, for editor tests and screenshots. Unknown keys included. */
        const val SAMPLE_PROFILE = """
        {
          "name": "Studio",
          "columns": 4,
          "rows": 2,
          "x_custom": { "keep": true },
          "pages": [
            {
              "id": "main",
              "name": "Main",
              "keys": [
                { "id": "play", "slot": 0, "label": "Play", "icon": "play-pause", "action": { "type": "media", "command": "playPause" } },
                { "id": "mute", "slot": 1, "label": "Mute", "icon": "mute", "background": "#1E3A5F", "action": { "type": "media", "command": "mute" } },
                { "id": "site", "slot": 2, "label": "Docs", "action": { "type": "openUrl", "url": "https://example.com/" } },
                { "id": "folder-tools", "slot": 4, "label": "Tools", "folder": "tools" }
              ]
            },
            {
              "id": "tools",
              "name": "Tools",
              "hidden": true,
              "keys": [ { "id": "tools-back", "slot": 0, "label": "Back", "back": true } ]
            },
            { "id": "stream", "name": "Stream", "keys": [] }
          ]
        }
        """
    }
}

/** Dry-run [FileOpener]: records the paths it was asked to open and answers [answer]; launches nothing. */
class RecordingFileOpener(var answer: OpenFileResult = OpenFileResult.Opened) : FileOpener {
    val opened = mutableListOf<Path>()

    override fun open(path: Path): OpenFileResult {
        opened.add(path)
        return answer
    }
}
