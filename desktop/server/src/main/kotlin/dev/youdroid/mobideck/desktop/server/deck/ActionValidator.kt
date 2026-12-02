package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Config-time validation of one `action` of profile.json (reference: `validateAction` in
 * desktop-companion/src/actions/validate.ts): pushes errors at [path] and returns the normalised
 * action only when the subtree is valid. The result is what `CommandBuilder.build` receives.
 *
 * The full port (hotkey whitelist per platform, URL rules, multi limits, normalisation) belongs to
 * `actions/` with the command builder; the profile loader takes it as this port.
 */
fun interface ActionValidator {
    fun validate(action: JsonElement, path: String, errors: MutableList<ValidationError>): JsonObject?
}

/**
 * Shape-only validator used until the full one is wired in: an object with a known `type`, or a
 * platform variant (`mac` / `windows`, at least one, no nesting); `multi` steps are checked
 * recursively up to depth 3. Content rules (whitelists, URLs, lengths) are left to the builder.
 */
object StructuralActionValidator : ActionValidator {
    private val TYPES = setOf(
        "hotkey", "openUrl", "openApp", "media", "text", "shell", "multi", "delay",
        "meeting", "snippet", "pasteClip", "sendClipboard", "sendFiles",
    )
    private const val MAX_MULTI_DEPTH = 3

    override fun validate(action: JsonElement, path: String, errors: MutableList<ValidationError>): JsonObject? =
        check(action, path, errors, inVariant = false, depth = 0)

    private fun check(action: JsonElement, path: String, errors: MutableList<ValidationError>, inVariant: Boolean, depth: Int): JsonObject? {
        fun fail(message: String): JsonObject? {
            errors += ValidationError(path, message)
            return null
        }
        if (action !is JsonObject) return fail("action must be an object")
        if (action["type"] == null) {
            if (inVariant) return fail("a platform variant cannot contain another variant")
            val sides = listOf("mac", "windows").filter { action[it] != null }
            if (sides.isEmpty()) return fail("action needs a \"type\" or a \"mac\" / \"windows\" variant")
            val before = errors.size
            sides.forEach { side -> check(action.getValue(side), "$path.$side", errors, inVariant = true, depth = depth) }
            return action.takeIf { errors.size == before }
        }
        val type = action.str("type") ?: return fail("action.type must be a string")
        if (type !in TYPES) return fail("unknown action type \"${type.take(32)}\"")
        if (type == "multi") {
            if (depth + 1 > MAX_MULTI_DEPTH) return fail("multi actions can be nested at most $MAX_MULTI_DEPTH deep")
            val steps = action["actions"] as? JsonArray
            if (steps == null || steps.isEmpty()) return fail("multi.actions must be a non-empty array")
            val before = errors.size
            steps.forEachIndexed { i, step -> check(step, "$path.actions[$i]", errors, inVariant = inVariant, depth = depth + 1) }
            return action.takeIf { errors.size == before }
        }
        return action
    }
}
