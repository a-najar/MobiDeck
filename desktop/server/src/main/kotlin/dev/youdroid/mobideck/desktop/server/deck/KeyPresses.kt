package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.Platform
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** What a press on a profile key does before anything runs. Reference: `routeKeyPress` in server.ts. */
sealed interface KeyRoute {
    /** Answer the phone directly. */
    data class Done(val ok: Boolean, val message: String? = null) : KeyRoute

    data class Run(val action: JsonObject) : KeyRoute
}

/** Gesture names on the wire (PROTOCOL.md v1.4). */
object Gestures {
    const val TAP = "tap"
    const val HOLD = "hold"
    const val DOUBLE = "double"
    val ALL = listOf(TAP, HOLD, DOUBLE)
}

/**
 * Pure routing of a press on [key]: folder/back keys from old clients, gestures the key doesn't have,
 * toggles (phase 3) and display-only live keys are answered directly; anything else runs an action.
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
    // Toggle keys need the live-key service (phase 3); until then they are reported, never run.
    if (key.toggle != null) return KeyRoute.Done(ok = false, message = "Toggle keys are not available")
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
 * Action → commands → run. Reference: the tail of `handlePress` in server.ts (prepare / relay come
 * with their phases). An exception from the runner becomes [RunOutcome.Threw], never escapes.
 */
class ActionExecution(
    private val builder: CommandBuilder,
    private val runner: ActionRunner,
    private val platform: Platform,
) {
    suspend fun run(action: JsonObject): RunOutcome {
        val commands = when (val built = builder.build(action, platform)) {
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

    companion object {
        const val ACTION_FAILED = "Action failed"
    }
}
