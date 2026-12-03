package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.storage.integerValue
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// A mutable copy of a JSON tree, so the edit transforms read like the reference (which mutates a
// `structuredClone` of the parsed profile.json). Objects are insertion-ordered maps, arrays are
// lists, leaves stay JsonPrimitive / JsonNull. An explicit JSON `null` is JsonNull, never a Kotlin
// null, so "absent" (no key) and "null" stay distinct.

internal typealias Raw = MutableMap<String, Any?>

internal fun JsonElement.toMutable(): Any = when (this) {
    is JsonObject -> LinkedHashMap<String, Any?>().also { copy -> forEach { (key, value) -> copy[key] = value.toMutable() } }
    is JsonArray -> mapTo(ArrayList()) { it.toMutable() }
    else -> this
}

internal fun Any?.toJson(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is Map<*, *> -> JsonObject(entries.associateTo(LinkedHashMap()) { (key, value) -> key as String to value.toJson() })
    is List<*> -> JsonArray(map { it.toJson() })
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    else -> error("not JSON: ${this::class}")
}

internal fun Raw.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun Raw.int(key: String): Int? = (this[key] as? JsonElement)?.integerValue()?.toInt()

@Suppress("UNCHECKED_CAST")
internal fun Raw.objectAt(key: String): Raw? = this[key] as? Raw

@Suppress("UNCHECKED_CAST")
internal fun Raw.listAt(key: String): MutableList<Any?>? = this[key] as? MutableList<Any?>

@Suppress("UNCHECKED_CAST")
internal fun pagesOf(profile: Raw): MutableList<Raw> = profile["pages"] as MutableList<Raw>

@Suppress("UNCHECKED_CAST")
internal fun keysOf(page: Raw): MutableList<Raw> = page["keys"] as MutableList<Raw>

// ---------------------------------------------------------------------------------------------
// Pure text helpers shared with the catalogue. Reference: profile-editor.ts.

private val COMBINING_MARKS = Regex("[\\u0300-\\u036f]")
private val NON_SLUG = Regex("[^a-z0-9]+")
private val WHITESPACE = Regex("(?U)\\s+")
private const val SLUG_MAX = 40

/** "Visual Studio Code" → "visual-studio-code"; non-Latin names fall back to [fallback]. */
fun slugify(name: String, fallback: String): String {
    val slug = Normalizer.normalize(name, Normalizer.Form.NFKD)
        .replace(COMBINING_MARKS, "")
        .lowercase(Locale.ROOT)
        .replace(NON_SLUG, "-")
        .trim('-')
        .take(SLUG_MAX)
        .trimEnd('-')
    return slug.ifEmpty { fallback }
}

/** [base], else `base-2`, `base-3`, … never colliding with [taken]. */
fun uniqueId(base: String, taken: Set<String>): String {
    if (base !in taken) return base
    return generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in taken }
}

/** Collapses whitespace and trims, the way labels and names are stored. */
fun cleanText(text: String): String = text.replace(WHITESPACE, " ").trim()

/** Shortens to [max] UTF-16 units with an ellipsis, without splitting a surrogate pair. */
fun fitText(text: String, max: Int): String {
    val clean = cleanText(text)
    if (clean.length <= max) return clean
    var cut = max - 1
    if (Character.isHighSurrogate(clean[cut - 1])) cut -= 1
    return "${clean.take(cut).trimEnd()}…"
}
