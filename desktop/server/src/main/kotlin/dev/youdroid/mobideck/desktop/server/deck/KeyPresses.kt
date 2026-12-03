package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.actions.ActionPreparer
import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.ActionValidation
import dev.youdroid.mobideck.desktop.server.actions.ActionValidator as ReferenceValidation
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.ClipboardHistoryView
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.PrepareContext
import dev.youdroid.mobideck.desktop.server.actions.Preparation
import dev.youdroid.mobideck.desktop.server.actions.SnippetTemplate
import dev.youdroid.mobideck.desktop.server.actions.toJson
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What a press on a profile key does before anything runs. Reference: `routeKeyPress` in server.ts. */
sealed interface KeyRoute {
    /** Answer the phone directly. */
    data class Done(val ok: Boolean, val message: String? = null) : KeyRoute

    data class Run(val action: JsonObject) : KeyRoute

    /** A tap on a `toggle` key: the live-key service flips it (`LiveKeyService.pressToggle`). */
    data class Toggle(val key: ConfigKey) : KeyRoute
}

/** Gesture names on the wire (PROTOCOL.md v1.4). */
object Gestures {
    const val TAP = "tap"
    const val HOLD = "hold"
    const val DOUBLE = "double"
    val ALL = listOf(TAP, HOLD, DOUBLE)
}

/**
 * Pure routing of a press on [key]: folder/back keys from old clients, gestures the key doesn't have
 * and display-only live keys are answered directly; a toggle's tap goes to the live-key service;
 * anything else runs an action.
 */
fun routeKeyPress(key: ConfigKey, gesture: String): KeyRoute {
    if (key.folder != null || key.back) {
        // v1.4 clients open folders themselves; only an older app sends this.
        return KeyRoute.Done(ok = false, message = "Update MobiDeck on your phone to open folders")
    }
    if (gesture == Gestures.HOLD || gesture == Gestures.DOUBLE) {
        val action = if (gesture == Gestures.HOLD) key.holdAction else key.doubleAction
        return action?.let(KeyRoute::Run)
            ?: KeyRoute.Done(ok = false, message = if (gesture == Gestures.HOLD) "This key has no hold action" else "This key has no double-tap action")
    }
    if (key.toggle != null) return KeyRoute.Toggle(key)
    val action = key.action ?: return KeyRoute.Done(ok = true) // a display-only live key
    return KeyRoute.Run(action)
}

/** Outcome of running a key's action; becomes `pressResult`. */
sealed interface RunOutcome {
    /** The action has no command on this computer (e.g. "Not available on this computer"); not a key failure. */
    data class Unavailable(val message: String) : RunOutcome

    /** The runner ran it; a failure here is reported to the window as a key failure. */
    data class Ran(val ok: Boolean, val message: String? = null, val accessibilityBlocked: Boolean = false) : RunOutcome

    /** The runner threw; reported as "Action failed". */
    data class Threw(val error: Exception) : RunOutcome
}

/**
 * Action → (press-time preparation) → commands → run. Reference: the tail of `handlePress` in
 * server.ts (relay comes with its phase). An exception from the runner becomes [RunOutcome.Threw],
 * never escapes.
 *
 * D4: `snippet` / `pasteClip` (also inside a multi or this computer's side of a platform variant) are
 * turned into `text` by [ActionPreparer] with the profile's [SnippetTemplate]s, one [now] per press
 * and the clipboard history ([clipboard]: the companion's `ClipboardHistoryStore`, whose
 * `readCurrent` reads the OS clipboard for `{clipboard}`; null = `pasteClip` answers "Clipboard
 * history is off"). A preparation failure is answered like an unavailable action (not a key failure),
 * as in the reference. Actions without those steps go to the builder unchanged.
 */
class ActionExecution(
    private val builder: CommandBuilder,
    private val runner: ActionRunner,
    private val platform: Platform,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val clipboard: ClipboardHistoryView? = null,
) {
    suspend fun run(action: JsonObject, snippets: List<SnippetTemplate> = emptyList()): RunOutcome {
        val runnable = when (val prepared = prepare(action, snippets)) {
            is Prepared.Ready -> prepared.action
            is Prepared.Failed -> return RunOutcome.Unavailable(prepared.message)
        }
        val commands = when (val built = builder.build(runnable, platform)) {
            is BuildResult.Unavailable -> return RunOutcome.Unavailable(built.message)
            is BuildResult.Ok -> built.commands
        }
        return try {
            val result = runner.run(commands)
            RunOutcome.Ran(result.ok, result.message, result.accessibilityBlocked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RunOutcome.Threw(e)
        }
    }

    private sealed interface Prepared {
        data class Ready(val action: JsonObject) : Prepared

        data class Failed(val message: String) : Prepared
    }

    private suspend fun prepare(action: JsonObject, snippets: List<SnippetTemplate>): Prepared {
        if (!needsPreparation(action)) return Prepared.Ready(action)
        // An invalid action goes to the builder as it is; it answers "Invalid action: …".
        val typed = (ReferenceValidation.validate(action) as? ActionValidation.Valid)?.action ?: return Prepared.Ready(action)
        return when (val prepared = ActionPreparer.prepare(typed, PrepareContext(snippets, now, platform, clipboard))) {
            is Preparation.Ready -> Prepared.Ready(prepared.action.toJson())
            is Preparation.Failed -> Prepared.Failed(prepared.message)
        }
    }

    companion object {
        const val ACTION_FAILED = "Action failed"
        private val PREPARED_TYPES = setOf("snippet", "pasteClip")

        /** True when [action] has a step that only becomes runnable at press time. */
        fun needsPreparation(action: JsonObject): Boolean {
            val type = action.str("type")
            return when {
                type == null -> listOf("mac", "windows").any { side -> action.obj(side)?.let(::needsPreparation) == true }
                type == "multi" -> (action["actions"] as? JsonArray).orEmpty().any { (it as? JsonObject)?.let(::needsPreparation) == true }
                else -> type in PREPARED_TYPES
            }
        }
    }
}

/**
 * The profile's `snippets` library (raw in [ProfileConfig.snippets]) as press-time templates;
 * malformed entries are skipped (the template itself is checked when it is expanded).
 */
fun snippetTemplates(raw: JsonElement?): List<SnippetTemplate> = (raw as? JsonArray).orEmpty().mapNotNull { item ->
    val snippet = item as? JsonObject ?: return@mapNotNull null
    val id = snippet.str("id") ?: return@mapNotNull null
    val text = snippet.str("text") ?: return@mapNotNull null
    SnippetTemplate(id, snippet.str("name") ?: id, text)
}
