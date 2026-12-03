package dev.youdroid.mobideck.desktop.server.snippets

import dev.youdroid.mobideck.desktop.server.actions.SnippetExpansion
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// v1.4 snippets: the `snippets` library of profile.json. Port of desktop-companion/src/snippets/
// config.ts (`SNIPPET_LIMITS`, `validateSnippets`) and the read-only part of edit.ts (`snippetUsage`).
// The placeholder grammar is `SnippetExpansion.parseTemplate` (actions/), shared with press-time
// expansion. Lengths are UTF-16 units, as in JS.

object SnippetLimits {
    const val MAX_SNIPPETS = 100
    const val MAX_NAME = 32
    const val MAX_TEXT = 2000
}

/** One entry of the library as the window lists it. */
data class SnippetConfig(val id: String, val name: String, val text: String)

private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")

/** config.ts `validateSnippets`: the library, or null with the reasons appended to [errors]. */
fun validateSnippets(value: JsonElement, path: String, errors: MutableList<ValidationError>): List<SnippetConfig>? {
    val before = errors.size
    if (value !is JsonArray || value.size > SnippetLimits.MAX_SNIPPETS) {
        errors += ValidationError(path, "must be an array of at most ${SnippetLimits.MAX_SNIPPETS} snippets")
        return null
    }
    val ids = mutableSetOf<String>()
    val snippets = mutableListOf<SnippetConfig>()
    value.forEachIndexed { i, raw ->
        val at = "$path[$i]"
        if (raw !is JsonObject) {
            errors += ValidationError(at, "must be an object { \"id\", \"name\", \"text\" }")
            return@forEachIndexed
        }
        val id = raw.string("id")
        when {
            id == null || !ID.matches(id) -> errors += ValidationError("$at.id", "must match [A-Za-z0-9_-]{1,64}")
            !ids.add(id) -> errors += ValidationError("$at.id", "duplicate snippet id \"$id\"")
        }
        val name = raw.string("name")
        if (name == null || name.isBlank() || name.length > SnippetLimits.MAX_NAME) {
            errors += ValidationError("$at.name", "must be a non-empty string of at most ${SnippetLimits.MAX_NAME} chars")
        }
        val text = raw.string("text")
        if (text == null || text.isEmpty() || text.length > SnippetLimits.MAX_TEXT) {
            errors += ValidationError("$at.text", "must be a non-empty string of at most ${SnippetLimits.MAX_TEXT} chars")
        } else {
            (SnippetExpansion.parseTemplate(text) as? SnippetExpansion.Template.Invalid)?.let { errors += ValidationError("$at.text", it.message) }
        }
        if (id != null && name != null && text != null) snippets += SnippetConfig(id, name, text)
    }
    return if (errors.size == before) snippets else null
}

/** The library of a VALID profile's raw `snippets` (anything malformed is skipped). */
fun snippetList(raw: JsonElement?): List<SnippetConfig> = (raw as? JsonArray).orEmpty().mapNotNull { item ->
    val snippet = item as? JsonObject ?: return@mapNotNull null
    SnippetConfig(snippet.string("id") ?: return@mapNotNull null, snippet.string("name") ?: return@mapNotNull null, snippet.string("text") ?: return@mapNotNull null)
}

/**
 * edit.ts `snippetUsage`: how many actions anywhere in [profile] (keys, gestures, multi steps, strip)
 * use snippet [id]. Walks raw JSON ([JsonElement]) or the editor's mutable copy (maps and lists).
 */
fun snippetUsage(profile: Any?, id: String): Int {
    var count = 0
    fun walk(value: Any?) {
        when (value) {
            is JsonArray -> value.forEach(::walk)
            is List<*> -> value.forEach(::walk)
            is Map<*, *> -> {
                if (value["type"].stringContent() == "snippet" && value["snippet"].stringContent() == id) count++
                for ((field, child) in value) if (field != "snippets") walk(child)
            }
        }
    }
    walk(profile)
    return count
}

private fun Any?.stringContent(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.string(key: String): String? = this[key].stringContent()
