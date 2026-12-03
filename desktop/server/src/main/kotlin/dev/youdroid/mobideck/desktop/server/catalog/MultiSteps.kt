package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.ActionValidation
import dev.youdroid.mobideck.desktop.server.actions.ActionValidator
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.toJson
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.gestureBlocker
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * v1.4 multi-step keys and per-key gestures in the editor. PURE. Reference:
 * desktop-companion/src/multi-step.ts. The editor edits a list of [StepRequest]s, never actions:
 * kept steps of the key's current action, new catalogue entries, apps from the installed-apps scan
 * and pauses. Everything is assembled here and then validated by the normal action validator, so a
 * step list that would make profile.json invalid is refused with a message instead of written.
 */
object MultiSteps {
    /** The current steps of an action on one platform and the pause between them. */
    data class KeySteps(val steps: List<JsonObject>, val delayMs: Int)

    /** A multi's steps, the action itself as one step, or none; for a platform variant, this computer's side only. */
    fun stepsOf(action: JsonObject?, platform: Platform): KeySteps {
        if (action == null) return KeySteps(emptyList(), ActionValidator.DEFAULT_MULTI_DELAY_MS)
        return when (action.string("type")) {
            // Only this computer's side can be edited here; the other side is left as it is.
            null -> platform.sideName?.let { action.objectAt(it) }?.let { stepsOf(it, platform) }
                ?: KeySteps(emptyList(), ActionValidator.DEFAULT_MULTI_DELAY_MS)
            "multi" -> KeySteps(
                (action["actions"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>(),
                action.number("delayMs")?.toInt() ?: ActionValidator.DEFAULT_MULTI_DELAY_MS,
            )
            else -> KeySteps(listOf(action), ActionValidator.DEFAULT_MULTI_DELAY_MS)
        }
    }

    fun gestureAction(key: ConfigKey, gesture: KeyGesture): JsonObject? = when (gesture) {
        KeyGesture.Tap -> key.action
        KeyGesture.Hold -> key.holdAction
        KeyGesture.Double -> key.doubleAction
    }

    fun loadKeySteps(config: ProfileConfig, keyId: String, gesture: KeyGesture, platform: Platform): KeyStepsResult {
        val key = config.findKey(keyId) ?: return KeyStepsResult.Refused("That key no longer exists.")
        gestureBlocker(key, gesture)?.let { return KeyStepsResult.Refused(it) }
        val (steps, delayMs) = stepsOf(gestureAction(key, gesture), platform)
        return KeyStepsResult.Loaded(KeyStepsView(keyId, gesture, key.label, delayMs, ActionDescriptions.stepViews(steps, platform)))
    }

    private sealed interface StepResult {
        data class Ok(val action: JsonObject) : StepResult

        data class Failed(val message: String) : StepResult
    }

    /** Builds one new step (catalogue entry, app or pause). */
    private fun buildStep(request: StepRequest, build: (String, ActionParams) -> CatalogBuild, context: CatalogContext): StepResult = when (request) {
        is StepRequest.Entry -> when (val built = build(request.entryId, request.params)) {
            is CatalogBuild.Refused -> StepResult.Failed(built.message)
            is CatalogBuild.Built -> built.key.action?.let(StepResult::Ok)
                ?: StepResult.Failed("That action can’t be a step (it is a whole key of its own).")
        }
        is StepRequest.App -> {
            val side = context.platform.sideName
            val app = context.findApp(request.appPath)
            when {
                side == null -> StepResult.Failed("Apps can only be added on macOS and Windows.")
                app == null -> StepResult.Failed("That app is not in the list of installed apps. Refresh the list and try again.")
                else -> StepResult.Ok(JsonObject(mapOf(side to action("openApp", "app" to app.path))))
            }
        }
        is StepRequest.Delay -> StepResult.Ok(action("delay", "ms" to request.ms))
        is StepRequest.Keep -> StepResult.Failed("Only new steps can be described.")
    }

    fun describeStep(request: StepRequest, build: (String, ActionParams) -> CatalogBuild, context: CatalogContext): StepDescription =
        when (val built = buildStep(request, build, context)) {
            is StepResult.Failed -> StepDescription.Refused(built.message)
            is StepResult.Ok -> StepDescription.Described(ActionDescriptions.stepViews(listOf(built.action), context.platform).first())
        }

    /**
     * The key's new action from the editor's step list. A single step without pauses stays a plain
     * action (so "choose an action for hold" never wraps it in a multi); anything else is a `multi`.
     * The result has passed the config validator (and is its normalised form).
     */
    fun assembleSteps(
        requests: List<StepRequest>,
        delayMs: Int,
        current: List<JsonObject>,
        build: (String, ActionParams) -> CatalogBuild,
        context: CatalogContext,
    ): StepsBuild {
        val maxSteps = ActionValidator.MAX_MULTI_ACTIONS
        if (requests.isEmpty()) return StepsBuild.Refused("Add at least one step.")
        if (requests.size > maxSteps) return StepsBuild.Refused("A key can have at most $maxSteps steps (pauses count as steps).")
        if (delayMs !in 0..ActionValidator.MAX_MULTI_DELAY_MS) {
            return StepsBuild.Refused("The pause between steps must be 0–${ActionValidator.MAX_MULTI_DELAY_MS} ms.")
        }
        val steps = mutableListOf<JsonObject>()
        for ((index, request) in requests.withIndex()) {
            val number = "Step ${index + 1}"
            if (request is StepRequest.Keep) {
                val kept = current.getOrNull(request.index) ?: return StepsBuild.Refused("$number no longer exists. Reopen the steps and try again.")
                steps += kept
                continue
            }
            if (request is StepRequest.Delay && request.ms !in 0..ActionValidator.MAX_DELAY_STEP_MS) {
                return StepsBuild.Refused("$number: a pause must be 0–${ActionValidator.MAX_DELAY_STEP_MS} ms.")
            }
            when (val built = buildStep(request, build, context)) {
                is StepResult.Failed -> return StepsBuild.Refused("$number: ${built.message}")
                is StepResult.Ok -> steps += built.action
            }
        }
        if (steps.all { it.string("type") == "delay" }) return StepsBuild.Refused("Add at least one step that does something (not only pauses).")

        val single = steps.size == 1
        val candidate = steps.singleOrNull() ?: action("multi", "actions" to JsonArray(steps), "delayMs" to delayMs)
        val total = if (single) 0 else delayMs * (steps.size - 1) + steps.sumOf { if (it.string("type") == "delay") it.number("ms")?.toInt() ?: 0 else 0 }
        if (total > ActionValidator.MAX_MULTI_TOTAL_DELAY_MS) {
            val seconds = String.format(Locale.ROOT, "%.1f", total / MS_PER_SECOND)
            return StepsBuild.Refused("All pauses together come to $seconds s; at most ${ActionValidator.MAX_MULTI_TOTAL_DELAY_MS / 1000} s.")
        }
        return when (val validation = ActionValidator.validate(candidate)) {
            is ActionValidation.Valid -> StepsBuild.Built(validation.action.toJson())
            is ActionValidation.Invalid -> StepsBuild.Refused(validation.errors.joinToString("; ") { it.message }.ifEmpty { "Those steps are not valid." })
        }
    }

    private const val MS_PER_SECOND = 1000.0
}
