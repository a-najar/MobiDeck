package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.checkImageSpec
import dev.youdroid.mobideck.desktop.server.deck.isIconName
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.desktop.server.storage.booleanValue
import dev.youdroid.mobideck.desktop.server.storage.stringValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// v1.2 Touch strip: the `touchStrip` block of profile.json — types, defaults and PURE validation.
// Reference: desktop-companion/src/strip/config.ts. Like keys, every strip item carries its action
// here; only labels / icons ever reach the phone.

object StripLimits {
    const val MAX_ITEMS = 12
    const val MAX_CONTROLS = 6
    const val MAX_SCRUBBER_ITEMS = 64
    const val MAX_LABEL = 24
    const val MAX_GLYPH = 4
    const val MAX_APPS = 100
    const val MAX_APP_KEY = 256
}

/** Built-in control-strip entries, in the order the window lists them (wire / profile.json names). */
enum class ControlId(val wire: String) {
    Brightness("brightness"),
    Volume("volume"),
    Mute("mute"),
    PlayPause("playPause"),
    Previous("previous"),
    Next("next"),
    ;

    /** The system slider behind this control, or null for a button. */
    val slider: SliderId? get() = SliderId.fromWire(wire)

    companion object {
        fun fromWire(value: String): ControlId? = entries.firstOrNull { it.wire == value }
    }
}

/** Built-ins that may also be placed in an app region (`items` / `apps`), written as a string. */
val ITEM_BUILTIN_IDS: List<String> = listOf("emoji", "mute", "playPause", "previous", "next")

val DEFAULT_CONTROLS: List<ControlId> = listOf(ControlId.Brightness, ControlId.Volume, ControlId.Mute, ControlId.PlayPause)

/** User item ids that would collide with the server's own strip ids. */
val RESERVED_ITEM_IDS: Set<String> = setOf("esc", "app") + ControlId.entries.map { it.wire } + ITEM_BUILTIN_IDS

sealed interface StripItemConfig {
    val id: String
}

data class StripButtonConfig(
    override val id: String,
    val label: String,
    val icon: String? = null,
    val glyph: String? = null,
    val background: String? = null,
    /** Image source like a key's: a path, `app:<name>`, JSON `null` (no automatic picture), or Kotlin null = absent. */
    val image: JsonElement? = null,
    val action: JsonObject,
) : StripItemConfig

data class StripScrubberEntryConfig(
    val label: String,
    val icon: String? = null,
    val glyph: String? = null,
    val action: JsonObject,
)

data class StripScrubberConfig(
    override val id: String,
    val label: String,
    val icon: String? = null,
    val glyph: String? = null,
    val items: List<StripScrubberEntryConfig>,
) : StripItemConfig

/** A built-in (`"emoji"`, `"mute"`, …) placed by name. */
data class StripBuiltinRef(override val id: String) : StripItemConfig

data class StripAppEntry(
    /** App name, macOS bundle id, or Windows exe name — matched case-insensitively. */
    val match: String,
    val items: List<StripItemConfig>,
)

data class StripConfig(
    val enabled: Boolean = true,
    val escape: Boolean = true,
    val functionKeys: Boolean = true,
    val controls: List<ControlId> = DEFAULT_CONTROLS,
    /** Use the built-in per-app defaults (browsers, Finder, IDEs, …) for apps not in [apps]. */
    val builtInApps: Boolean = true,
    /** The user's default app region; null → the built-in fallback (media buttons). */
    val items: List<StripItemConfig>? = null,
    val apps: List<StripAppEntry> = emptyList(),
) {
    companion object {
        val DEFAULT = StripConfig()
    }
}

private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val COLOR = Regex("^#[0-9A-Fa-f]{6}$")
private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")
private const val KNOWN_FIELDS = "enabled, escape, functionKeys, controls, builtInApps, items, apps"

/** An action validator that keeps any object: for re-reading a block the profile loader already validated. */
private val ALREADY_VALIDATED = ActionValidator { action, _, _ -> action as? JsonObject }

/**
 * The typed strip of an already-validated profile: its `touchStrip` block, or [StripConfig.DEFAULT]
 * when there is none (or, defensively, when it does not parse).
 */
fun stripConfigOf(config: ProfileConfig): StripConfig {
    val raw = config.touchStrip ?: return StripConfig.DEFAULT
    return validateStripConfig(raw, "touchStrip", mutableListOf(), ALREADY_VALIDATED) ?: StripConfig.DEFAULT
}

/** Validates the `touchStrip` block; pushes errors and returns the normalised config when valid. */
fun validateStripConfig(input: JsonElement, path: String, errors: MutableList<ValidationError>, actions: ActionValidator): StripConfig? {
    val before = errors.size
    fun err(at: String, message: String) {
        errors += ValidationError(at, message)
    }
    if (input !is JsonObject) {
        err(path, "must be an object with any of: $KNOWN_FIELDS")
        return null
    }
    fun flag(name: String): Boolean {
        val value = input[name] ?: return true
        val bool = value.booleanValue()
        if (bool == null) err("$path.$name", "must be true or false")
        return bool == true
    }
    val enabled = flag("enabled")
    val escape = flag("escape")
    val functionKeys = flag("functionKeys")
    val builtInApps = flag("builtInApps")

    var controls = DEFAULT_CONTROLS
    input["controls"]?.let { raw ->
        val allowed = ControlId.entries.joinToString(", ") { it.wire }
        if (raw !is JsonArray || raw.size > StripLimits.MAX_CONTROLS) {
            err("$path.controls", "must be an array of at most ${StripLimits.MAX_CONTROLS} of: $allowed")
        } else {
            val seen = mutableSetOf<ControlId>()
            controls = raw.mapIndexedNotNull { i, c ->
                val control = c.stringValue()?.let(ControlId::fromWire)
                when {
                    control == null -> null.also { err("$path.controls[$i]", "must be one of $allowed") }
                    !seen.add(control) -> null.also { err("$path.controls[$i]", "\"${control.wire}\" is listed twice") }
                    else -> control
                }
            }
        }
    }

    val items = input["items"]?.let { validateItemList(it, "$path.items", errors, actions) }

    val apps = mutableListOf<StripAppEntry>()
    input["apps"]?.let { raw ->
        if (raw !is JsonObject || raw.size > StripLimits.MAX_APPS) {
            err("$path.apps", "must be an object of at most ${StripLimits.MAX_APPS} entries: { \"<app name, bundle id or exe>\": [items…] }")
        } else {
            for ((match, list) in raw) {
                val at = "$path.apps[${JsonPrimitive(match.take(40))}]"
                if (match.isBlank() || match.length > StripLimits.MAX_APP_KEY || CONTROL_CHARS.containsMatchIn(match)) {
                    err(at, "app names must be 1..${StripLimits.MAX_APP_KEY} chars without control characters")
                    continue
                }
                validateItemList(list, at, errors, actions)?.let { apps += StripAppEntry(match.trim(), it) }
            }
        }
    }

    // Unknown fields are ignored, as everywhere else in profile.json.
    if (errors.size != before) return null
    return StripConfig(enabled, escape, functionKeys, controls, builtInApps, items, apps)
}

private fun validateItemList(input: JsonElement, path: String, errors: MutableList<ValidationError>, actions: ActionValidator): List<StripItemConfig>? {
    if (input !is JsonArray || input.size > StripLimits.MAX_ITEMS) {
        errors += ValidationError(path, "must be an array of at most ${StripLimits.MAX_ITEMS} items")
        return null
    }
    val before = errors.size
    val ids = mutableSetOf<String>()
    val items = mutableListOf<StripItemConfig>()
    input.forEachIndexed { i, raw ->
        val item = validateItem(raw, "$path[$i]", errors, actions) ?: return@forEachIndexed
        if (!ids.add(item.id)) {
            errors += ValidationError("$path[$i]", "duplicate id \"${item.id}\" in this list")
            return@forEachIndexed
        }
        items += item
    }
    return items.takeIf { errors.size == before }
}

private fun validateItem(raw: JsonElement, path: String, errors: MutableList<ValidationError>, actions: ActionValidator): StripItemConfig? {
    if (raw is JsonPrimitive && raw.isString) {
        if (raw.content in ITEM_BUILTIN_IDS) return StripBuiltinRef(raw.content)
        val names = ITEM_BUILTIN_IDS.joinToString(", ") { "\"$it\"" }
        errors += ValidationError(path, "built-in items are $names; anything else needs an object with id, label and action")
        return null
    }
    if (raw !is JsonObject) {
        errors += ValidationError(path, "must be an object or a built-in name such as \"emoji\"")
        return null
    }
    val before = errors.size
    fun err(field: String, message: String) {
        errors += ValidationError("$path.$field", message)
    }
    // `?? 'button'` in the reference: absent or null means a button.
    val kind = raw["kind"]?.takeUnless { it is JsonNull }?.let { it.stringValue() ?: "?" } ?: "button"
    if (kind != "button" && kind != "scrubber") err("kind", "must be \"button\" or \"scrubber\" (sliders are built-in controls)")

    val id = raw["id"]?.stringValue()
    when {
        id == null || !ID.matches(id) -> err("id", "must match [A-Za-z0-9_-]{1,64}")
        id in RESERVED_ITEM_IDS -> err("id", "\"$id\" is reserved for a built-in; use the string \"$id\" to place the built-in, or pick another id")
    }

    val face = validateFace(raw, path, errors, full = true)

    if (kind == "scrubber") {
        val entriesRaw = raw["items"]
        val entries = mutableListOf<StripScrubberEntryConfig>()
        if (entriesRaw !is JsonArray || entriesRaw.isEmpty() || entriesRaw.size > StripLimits.MAX_SCRUBBER_ITEMS) {
            err("items", "must be an array of 1..${StripLimits.MAX_SCRUBBER_ITEMS} entries")
        } else {
            entriesRaw.forEachIndexed { i, entryRaw ->
                val at = "$path.items[$i]"
                if (entryRaw !is JsonObject) {
                    errors += ValidationError(at, "must be an object with label/glyph/icon and action")
                    return@forEachIndexed
                }
                val entryFace = validateFace(entryRaw, at, errors, full = false)
                val action = entryRaw["action"]?.let { actions.validate(it, "$at.action", errors) }
                    ?: null.also { if (entryRaw["action"] == null) errors += ValidationError("$at.action", "is required") }
                if (entryFace != null && action != null) entries += StripScrubberEntryConfig(entryFace.label, entryFace.icon, entryFace.glyph, action)
            }
        }
        if (raw["action"] != null) err("action", "a scrubber has no action of its own; each entry in \"items\" has one")
        if (errors.size != before || face == null) return null
        return StripScrubberConfig(id!!, face.label, face.icon, face.glyph, entries)
    }

    val actionRaw = raw["action"]
    val action = if (actionRaw == null) null.also { err("action", "is required") } else actions.validate(actionRaw, "$path.action", errors)
    if (errors.size != before || face == null || action == null) return null
    return StripButtonConfig(id!!, face.label, face.icon, face.glyph, face.background, face.image, action)
}

private class Face(val label: String, val icon: String?, val glyph: String?, val background: String?, val image: JsonElement?)

/** label / icon / glyph (+ background / image when [full]). */
private fun validateFace(raw: JsonObject, path: String, errors: MutableList<ValidationError>, full: Boolean): Face? {
    val before = errors.size
    fun err(field: String, message: String) {
        errors += ValidationError("$path.$field", message)
    }
    val labelRaw = raw["label"]?.takeUnless { it is JsonNull }
    val label = if (labelRaw == null) "" else labelRaw.stringValue()
    if (label == null || label.length > StripLimits.MAX_LABEL) err("label", "must be a string of at most ${StripLimits.MAX_LABEL} chars")
    val iconRaw = raw["icon"]
    val icon = iconRaw?.stringValue()
    if (iconRaw != null && (icon == null || !isIconName(icon))) err("icon", "must be one of the icon names in PROTOCOL.md v1.3 (e.g. \"back\", \"reload\")")
    val glyphRaw = raw["glyph"]
    val glyph = glyphRaw?.stringValue()
    if (glyphRaw != null && (glyph == null || glyph.isEmpty() || glyph.length > StripLimits.MAX_GLYPH)) {
        err("glyph", "must be a string of 1..${StripLimits.MAX_GLYPH} chars")
    }
    val backgroundRaw = raw["background"]
    val image = raw["image"]
    if (full) {
        if (backgroundRaw != null && backgroundRaw.stringValue()?.let(COLOR::matches) != true) err("background", "must be a #RRGGBB hex colour")
        image?.let(::checkImageSpec)?.let { err("image", it) }
    } else if (backgroundRaw != null || image != null) {
        err(if (backgroundRaw != null) "background" else "image", "is not supported on scrubber entries")
    }
    if (errors.size != before) return null
    return Face(label!!, icon, glyph, if (full) backgroundRaw?.stringValue() else null, if (full) image else null)
}
