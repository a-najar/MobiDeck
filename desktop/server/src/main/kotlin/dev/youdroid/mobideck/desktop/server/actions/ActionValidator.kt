package dev.youdroid.mobideck.desktop.server.actions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One config error: where (`pages[0].keys[2].action`) and what. */
data class ValidationError(val path: String, val message: String)

/**
 * Config-time validation and normalisation of one action. Reference:
 * desktop-companion/src/actions/validate.ts — same limits, same messages, same normalisation
 * (hotkey keys lower-cased, URLs WHATWG-normalised, relay ids lower-cased, multi `delayMs`
 * defaulted). Rejecting bad input here means a typo shows up when the file is saved, not when
 * someone taps the key.
 */
object ActionValidator {
    const val MAX_MULTI_DEPTH = 3
    const val MAX_MULTI_ACTIONS = 20
    const val MAX_MULTI_DELAY_MS = 10_000
    const val DEFAULT_MULTI_DELAY_MS = 100
    const val MAX_TEXT_LENGTH = 2000
    const val MAX_APP_LENGTH = 256
    const val MAX_URL_LENGTH = 2048
    const val MAX_SHELL_LENGTH = 4096
    const val MAX_DELAY_STEP_MS = 10_000
    const val MAX_MULTI_TOTAL_DELAY_MS = 60_000
    const val MAX_CLIP_INDEX = 19
    const val MAX_RELAY_TARGET_NAME = 64

    private val SNIPPET_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val RELAY_TARGET = Regex("^(other|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$")

    /** Validates [value] at [path]; adds to [errors] and returns null when this subtree is invalid. */
    fun validate(value: JsonElement?, path: String, errors: MutableList<ValidationError>): Action? =
        Walk(errors).action(value, path, Scope.Any, multiDepth = 0)

    /** Convenience: the action, or every error found. */
    fun validate(value: JsonElement?, path: String = "action"): ActionValidation {
        val errors = mutableListOf<ValidationError>()
        val action = validate(value, path, errors)
        return if (action != null && errors.isEmpty()) ActionValidation.Valid(action) else ActionValidation.Invalid(errors)
    }

    /** Which platforms an action must be able to run on, given where it sits in the config. */
    private enum class Scope { Any, Mac, Windows }

    private class Walk(private val errors: MutableList<ValidationError>) {
        private fun fail(path: String, message: String): Action? {
            errors += ValidationError(path, message)
            return null
        }

        fun action(value: JsonElement?, path: String, scope: Scope, multiDepth: Int): Action? {
            if (value !is JsonObject) return fail(path, "action must be an object")
            val type = value["type"]
            if (type == null) return variant(value, path, scope, multiDepth)
            return when ((type as? JsonPrimitive)?.takeIf { it.isString }?.content) {
                "hotkey" -> hotkey(value, path, scope)
                "openUrl" -> openUrl(value, path)
                "openApp" -> value.name("app")?.let(Action::OpenApp)
                    ?: fail(path, "openApp.app must be a non-empty string of at most $MAX_APP_LENGTH chars without control characters")
                "media" -> media(value, path)
                "text" -> value.string("text")?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT_LENGTH }?.let(Action::Text)
                    ?: fail(path, "text.text must be a non-empty string of at most $MAX_TEXT_LENGTH chars")
                "shell" -> value.string("command")?.takeIf { it.isNotBlank() && it.length <= MAX_SHELL_LENGTH }?.let(Action::Shell)
                    ?: fail(path, "shell.command must be a non-empty string of at most $MAX_SHELL_LENGTH chars")
                "multi" -> multi(value, path, scope, multiDepth)
                "delay" -> delay(value, path, multiDepth)
                "meeting" -> meeting(value, path)
                // That the id names a snippet of the profile is checked by the profile loader.
                "snippet" -> value.string("snippet")?.takeIf(SNIPPET_ID::matches)?.let(Action::Snippet)
                    ?: fail(path, "snippet.snippet must be a snippet id ([A-Za-z0-9_-]{1,64})")
                "pasteClip" -> value.integer("index")?.takeIf { it in 0..MAX_CLIP_INDEX }?.let(Action::PasteClip)
                    ?: fail(path, "pasteClip.index must be an integer 0..$MAX_CLIP_INDEX")
                "sendClipboard", "sendFiles" -> relay(value, path, multiDepth)
                else -> fail(path, "unknown action type ${type.jsonLiteral()}")
            }
        }

        private fun hotkey(value: JsonObject, path: String, scope: Scope): Action? {
            val keys = (value["keys"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            if (keys == null || keys.any { it == null }) return fail(path, "hotkey.keys must be an array of strings")
            val strings = keys.filterNotNull()
            val split = when (val result = HotkeyKeys.split(strings)) {
                is HotkeySplit.Invalid -> return fail(path, "hotkey ${result.reason}")
                is HotkeySplit.Ok -> result.hotkey
            }
            // Only reject platform gaps when the action can *only* run on that platform; a shared
            // action that can't run on one OS reports "not available" at press time instead.
            scope.platform?.let { platform ->
                HotkeyKeys.unavailableReason(split, platform)?.let { return fail(path, "hotkey $it") }
            }
            return Action.Hotkey(strings.map(String::lowercase))
        }

        private fun openUrl(value: JsonObject, path: String): Action? {
            val url = value.string("url")
            if (url == null || url.length > MAX_URL_LENGTH) return fail(path, "openUrl.url must be a string of at most $MAX_URL_LENGTH chars")
            return HttpUrls.normalise(url)?.let(Action::OpenUrl) ?: fail(path, "openUrl.url must be an absolute http:// or https:// URL")
        }

        private fun media(value: JsonObject, path: String): Action? {
            val command = value.string("command")?.let(MediaCommand::fromWire)
                ?: return fail(path, "media.command must be one of ${MediaCommand.entries.joinToString(", ") { it.wire }}")
            if (value["app"] == null) return Action.Media(command)
            val app = value.name("app")
                ?: return fail(path, "media.app must be a non-empty string of at most $MAX_APP_LENGTH chars without control characters")
            return Action.Media(command, app)
        }

        private fun delay(value: JsonObject, path: String, multiDepth: Int): Action? {
            // Only meaningful between steps; at the top level it would be a key that does nothing.
            if (multiDepth == 0) return fail(path, "delay is only allowed as a step of a multi action")
            return value.integer("ms")?.takeIf { it in 0..MAX_DELAY_STEP_MS }?.let(Action::Delay)
                ?: fail(path, "delay.ms must be an integer 0..$MAX_DELAY_STEP_MS")
        }

        private fun meeting(value: JsonObject, path: String): Action? {
            val command = value.string("command")?.let(MeetingCommand::fromWire)
                ?: return fail(path, "meeting.command must be one of ${MeetingCommand.entries.joinToString(", ") { it.wire }}")
            if (value["app"] == null) return Action.Meeting(command)
            val app = value.string("app")?.let(MeetingApp::fromWire)
                ?: return fail(path, "meeting.app must be one of ${MeetingApp.entries.joinToString(", ") { it.wire }}")
            return Action.Meeting(command, app)
        }

        private fun relay(value: JsonObject, path: String, multiDepth: Int): Action? {
            val type = (value["type"] as JsonPrimitive).content
            // A transfer starts in the background and answers right away: it can't be a step of a sequence.
            if (multiDepth > 0) return fail(path, "$type can't be a step of a multi action")
            val to = value.string("to")?.takeIf(RELAY_TARGET::matches) ?: return fail(path, "$type.to must be \"other\" or a computer id")
            val target = if (to == "other") to else to.lowercase()
            val toName = if (value["toName"] == null) {
                null
            } else {
                value.string("toName")?.takeIf { it.isNotBlank() && it.length <= MAX_RELAY_TARGET_NAME && !hasControlChars(it) }
                    ?: return fail(path, "$type.toName must be a short name without control characters")
            }
            return if (type == "sendClipboard") Action.SendClipboard(target, toName) else Action.SendFiles(target, toName)
        }

        private fun variant(value: JsonObject, path: String, scope: Scope, multiDepth: Int): Action? {
            if (value["mac"] == null && value["windows"] == null) {
                return fail(path, "action needs a \"type\", or a \"mac\" and/or \"windows\" variant")
            }
            val before = errors.size
            var mac: Action? = null
            var windows: Action? = null
            for ((side, sideScope) in listOf("mac" to Scope.Mac, "windows" to Scope.Windows)) {
                val inner = value[side] ?: continue
                // A variant nested under the other platform's variant could never run.
                if (scope != Scope.Any && scope != sideScope) continue
                if (inner is JsonObject && inner["type"] == null) {
                    errors += ValidationError("$path.$side", "platform variants cannot be nested")
                    continue
                }
                val action = action(inner, "$path.$side", sideScope, multiDepth)
                if (sideScope == Scope.Mac) mac = action else windows = action
            }
            return if (errors.size == before) Action.PlatformVariant(mac, windows) else null
        }

        private fun multi(value: JsonObject, path: String, scope: Scope, multiDepth: Int): Action? {
            val depth = multiDepth + 1
            if (depth > MAX_MULTI_DEPTH) return fail(path, "multi actions can be nested at most $MAX_MULTI_DEPTH deep")
            val actions = value["actions"] as? JsonArray
            if (actions == null || actions.isEmpty() || actions.size > MAX_MULTI_ACTIONS) {
                return fail(path, "multi.actions must be an array of 1 to $MAX_MULTI_ACTIONS actions")
            }
            val delayMs = if (value["delayMs"] == null || value["delayMs"] is JsonNull) DEFAULT_MULTI_DELAY_MS else value.integer("delayMs")
            if (delayMs == null || delayMs !in 0..MAX_MULTI_DELAY_MS) return fail(path, "multi.delayMs must be an integer 0..$MAX_MULTI_DELAY_MS")
            val before = errors.size
            val children = actions.mapIndexed { i, child -> action(child, "$path.actions[$i]", scope, depth) }
            if (errors.size != before) return null
            val steps = children.filterNotNull()
            if (steps.all { it is Action.Delay }) return fail(path, "multi.actions must contain at least one step that is not a delay")
            val total = delayMs * (steps.size - 1) + steps.sumOf { (it as? Action.Delay)?.ms ?: 0 }
            if (total > MAX_MULTI_TOTAL_DELAY_MS) return fail(path, "multi pauses add up to $total ms; at most $MAX_MULTI_TOTAL_DELAY_MS ms")
            return Action.Multi(steps, delayMs)
        }

        private val Scope.platform: Platform?
            get() = when (this) {
                Scope.Any -> null
                Scope.Mac -> Platform.Mac
                Scope.Windows -> Platform.Windows
            }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A JSON number that is an integer (JS `Number.isInteger`: 3.0 counts), within Int range. */
    private fun JsonObject.integer(key: String): Int? {
        val primitive = (this[key] as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
        val number = primitive.content.toDoubleOrNull() ?: return null
        if (number % 1.0 != 0.0 || number !in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) return null
        return number.toInt()
    }

    /** An app / player name: non-blank, at most [MAX_APP_LENGTH] chars, no control characters. */
    private fun JsonObject.name(key: String): String? =
        string(key)?.takeIf { it.isNotBlank() && it.length <= MAX_APP_LENGTH && !hasControlChars(it) }

    private fun JsonElement.jsonLiteral(): String = toString()
}

sealed interface ActionValidation {
    data class Valid(val action: Action) : ActionValidation

    data class Invalid(val errors: List<ValidationError>) : ActionValidation
}

/** U+0000–U+001F and U+007F, as the reference's CONTROL_CHARS. */
internal fun hasControlChars(text: String): Boolean = text.any { it.code < 0x20 || it.code == 0x7f }
