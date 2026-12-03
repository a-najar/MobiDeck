package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.StructuralActionValidator
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.images.MAX_IMAGE_BYTES
import dev.youdroid.mobideck.desktop.server.images.sha256Hex
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.desktop.server.storage.integerValue
import dev.youdroid.mobideck.desktop.server.storage.stringValue
import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// v1.4 deck file: one profile + its key images as a single JSON file (PROTOCOL.md "Deck file").
// PURE validation of an incoming file. Reference: desktop-companion/src/profiles/bundle.ts.
//
// Import is the risky direction: a shared deck is someone else's config. So the validator
//  - verifies every image's bytes against its hash and the PNG size limit,
//  - rejects `bundle:<hash>` references that have no image,
//  - validates the profile exactly like profile.json, and
//  - reports every shell / openApp action so the importer can make the user confirm them.

const val DECK_FORMAT = "mobideck-deck"
const val DECK_VERSION = 1
const val BUNDLE_IMAGE_PREFIX = "bundle:"

object DeckLimits {
    const val MAX_FILE_BYTES = 8 * 1024 * 1024
    const val MAX_IMAGES = 200
}

private val HASH = Regex("^[0-9a-f]{64}$")
private val BASE64 = Regex("^[A-Za-z0-9+/]*={0,2}$")
private const val MAX_PATH_SEGMENT = 64
private const val MAX_APP_MATCH_IN_PATH = 40

/** A validated deck file. [profileJson] is the profile as written (image sources still `bundle:<hash>`). */
class DeckBundle(val profileJson: JsonObject, val config: ProfileConfig, val images: Map<String, ByteArray>, val risky: List<RiskyAction>)

sealed interface BundleResult {
    class Ok(val bundle: DeckBundle) : BundleResult

    data class Invalid(val errors: List<ValidationError>) : BundleResult
}

fun parseDeckBundle(text: String, validator: ActionValidator = StructuralActionValidator): BundleResult {
    if (text.toByteArray(Charsets.UTF_8).size > DeckLimits.MAX_FILE_BYTES) {
        return BundleResult.Invalid(listOf(ValidationError("$", "deck files are at most ${DeckLimits.MAX_FILE_BYTES} bytes")))
    }
    val json = try {
        Json.parseToJsonElement(text)
    } catch (e: SerializationException) {
        return BundleResult.Invalid(listOf(ValidationError("$", "invalid JSON: ${e.message}")))
    }
    return validateDeckBundle(json, validator)
}

fun validateDeckBundle(input: JsonElement, validator: ActionValidator = StructuralActionValidator): BundleResult {
    if (input !is JsonObject) return BundleResult.Invalid(listOf(ValidationError("$", "must be a JSON object")))
    val errors = mutableListOf<ValidationError>()
    if (input["format"]?.stringValue() != DECK_FORMAT) errors += ValidationError("format", "must be \"$DECK_FORMAT\"")
    if (input["version"]?.integerValue() != DECK_VERSION.toLong()) errors += ValidationError("version", "must be $DECK_VERSION")

    val images = linkedMapOf<String, ByteArray>()
    val imagesRaw = input["images"] ?: JsonObject(emptyMap())
    if (imagesRaw !is JsonObject || imagesRaw.size > DeckLimits.MAX_IMAGES) {
        errors += ValidationError("images", "must be an object of at most ${DeckLimits.MAX_IMAGES} images")
    } else {
        for ((hash, data) in imagesRaw) {
            val at = "images.${hash.take(MAX_PATH_SEGMENT)}"
            if (!HASH.matches(hash)) {
                errors += ValidationError(at, "key must be a sha256 (64 lowercase hex)")
                continue
            }
            val bytes = data.stringValue()?.takeIf(BASE64::matches)?.let(::decodeBase64)
            when {
                bytes == null -> errors += ValidationError(at, "must be base64 PNG data")
                bytes.size > MAX_IMAGE_BYTES -> errors += ValidationError(at, "image is larger than $MAX_IMAGE_BYTES bytes")
                sha256Hex(bytes) != hash -> errors += ValidationError(at, "image bytes do not match their hash")
                else -> images[hash] = bytes
            }
        }
    }

    val profileJson = input["profile"] as? JsonObject
    if (profileJson == null) {
        errors += ValidationError("profile", "must be a profile object")
        return BundleResult.Invalid(errors)
    }

    // Swap every bundle reference for a placeholder profile validation accepts, checking it names an
    // image of this file. (The importer writes the image and stores its real path.)
    val forValidation = rewriteImageFields(profileJson) { value, path ->
        val text = value?.stringValue()
        if (text == null || !text.startsWith(BUNDLE_IMAGE_PREFIX)) return@rewriteImageFields ImageField.Keep
        val hash = text.removePrefix(BUNDLE_IMAGE_PREFIX)
        if (hash !in images) errors += ValidationError("profile.$path", "no image ${hash.take(MAX_PATH_SEGMENT)} in this deck file")
        ImageField.Set(JsonPrimitive("images/$hash.png"))
    }

    val validated = validateProfileConfig(forValidation, validator)
    if (validated is ConfigResult.Invalid) errors += validated.errors.map { ValidationError("profile.${it.path}", it.message) }
    if (errors.isNotEmpty() || validated !is ConfigResult.Ok) return BundleResult.Invalid(errors)
    return BundleResult.Ok(DeckBundle(profileJson, validated.config, images, riskyActions(validated.config)))
}

/** What to do with one `image` field of [rewriteImageFields]. */
sealed interface ImageField {
    data object Keep : ImageField

    data object Remove : ImageField

    data class Set(val value: JsonElement) : ImageField
}

/**
 * A copy of [profile] with every `image` field of keys and Touch-strip buttons passed through
 * [visit] (bundle.ts `forEachImageField`); [visit] gets the current value (null when absent) and the
 * field's path for messages, e.g. `pages[0].keys[3].image` or `touchStrip.apps["Safari"][0].image`.
 */
fun rewriteImageFields(profile: JsonObject, visit: (value: JsonElement?, path: String) -> ImageField): JsonObject {
    fun rewriteHolder(holder: JsonElement, path: String): JsonElement {
        if (holder !is JsonObject) return holder
        return when (val change = visit(holder["image"], "$path.image")) {
            ImageField.Keep -> holder
            ImageField.Remove -> JsonObject(holder - "image")
            is ImageField.Set -> JsonObject(holder + ("image" to change.value))
        }
    }
    fun rewriteItems(items: JsonElement?, base: String): JsonElement? =
        (items as? JsonArray)?.let { list -> JsonArray(list.mapIndexed { i, item -> rewriteHolder(item, "$base[$i]") }) } ?: items

    val result = profile.toMutableMap()
    (profile["pages"] as? JsonArray)?.let { pages ->
        result["pages"] = JsonArray(
            pages.mapIndexed { p, page ->
                val keys = (page as? JsonObject)?.get("keys") as? JsonArray ?: return@mapIndexed page
                JsonObject(page + ("keys" to JsonArray(keys.mapIndexed { k, key -> rewriteHolder(key, "pages[$p].keys[$k]") })))
            },
        )
    }
    (profile["touchStrip"] as? JsonObject)?.let { strip ->
        val next = strip.toMutableMap()
        rewriteItems(strip["items"], "touchStrip.items")?.let { next["items"] = it }
        // profile.json writes per-app items as { "<app>": [items…] }.
        (strip["apps"] as? JsonObject)?.let { apps ->
            next["apps"] = JsonObject(apps.mapValues { (match, list) -> rewriteItems(list, "touchStrip.apps[${appInPath(match)}]") ?: list })
        }
        result["touchStrip"] = JsonObject(next)
    }
    return JsonObject(result)
}

/** shell and openApp actions anywhere in the profile: keys (incl. gestures, toggles, multi) and the Touch strip. */
fun riskyActions(config: ProfileConfig): List<RiskyAction> {
    val out = mutableListOf<RiskyAction>()
    fun walk(action: JsonElement?, path: String) {
        if (action !is JsonObject) return
        when (action["type"]?.stringValue()) {
            null -> {
                walk(action["mac"], "$path.mac")
                walk(action["windows"], "$path.windows")
            }
            "multi" -> (action["actions"] as? JsonArray)?.forEachIndexed { i, step -> walk(step, "$path.actions[$i]") }
            "shell" -> out += RiskyAction(path, RiskyAction.Kind.Shell, action["command"]?.stringValue().orEmpty())
            "openApp" -> out += RiskyAction(path, RiskyAction.Kind.OpenApp, action["app"]?.stringValue().orEmpty())
        }
    }
    config.pages.forEachIndexed { p, page ->
        page.keys.forEachIndexed { k, key ->
            val base = "pages[$p].keys[$k]"
            walk(key.action, "$base.action")
            walk(key.holdAction, "$base.holdAction")
            walk(key.doubleAction, "$base.doubleAction")
            key.toggle?.takeIf { "on" in it }?.let { toggle ->
                walk(toggle["on"], "$base.toggle.on")
                walk(toggle["off"], "$base.toggle.off")
            }
        }
    }
    // Touch-strip buttons and scrubber entries run actions too (the strip block is raw until phase 3).
    fun walkItems(items: JsonElement?, base: String) {
        (items as? JsonArray)?.forEachIndexed { i, item ->
            if (item !is JsonObject) return@forEachIndexed
            when (item["kind"]?.stringValue() ?: "button") {
                "button" -> walk(item["action"], "$base[$i].action")
                "scrubber" -> (item["items"] as? JsonArray)?.forEachIndexed { e, entry -> walk((entry as? JsonObject)?.get("action"), "$base[$i].items[$e].action") }
            }
        }
    }
    (config.touchStrip as? JsonObject)?.let { strip ->
        walkItems(strip["items"], "touchStrip.items")
        (strip["apps"] as? JsonObject)?.forEach { (match, list) -> walkItems(list, "touchStrip.apps[${appInPath(match)}]") }
    }
    return out
}

/** `JSON.stringify(match.slice(0, 40))`. */
private fun appInPath(match: String): String = JsonPrimitive(match.take(MAX_APP_MATCH_IN_PATH)).toString()

private fun decodeBase64(text: String): ByteArray? = try {
    Base64.getDecoder().decode(text)
} catch (_: IllegalArgumentException) {
    null
}
