package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.live.validateLiveConfig
import dev.youdroid.mobideck.desktop.server.live.validateToggleConfig
import dev.youdroid.mobideck.desktop.server.follow.validateFollowApps
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.desktop.server.storage.booleanValue
import dev.youdroid.mobideck.desktop.server.storage.integerValue
import dev.youdroid.mobideck.desktop.server.storage.stringValue
import dev.youdroid.mobideck.desktop.server.strip.validateStripConfig
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

// Profile config (profile.json): validation and model. Pure. Reference: desktop-companion/src/config.ts.
// Phase 1 ports what the layout and the key -> action lookup need. The v1.2+ blocks owned by later
// phases (`touchStrip`, `followApps`, `snippets`) are kept as raw JSON and only shape-checked, so a
// profile written by the Electron build still loads. `toggle` / `live` are validated as the reference
// does (live/LiveConfig.kt) and kept as written.

object ProfileLimits {
    const val MIN_COLUMNS = 1
    const val MAX_COLUMNS = 8
    const val MIN_ROWS = 1
    const val MAX_ROWS = 6
    const val MIN_PAGES = 1
    const val MAX_PAGES = 20
    const val MAX_PROFILE_NAME = 64
    const val MAX_PAGE_NAME = 32
    const val MAX_LABEL = 24
    const val MAX_GLYPH = 4
}

/** One key. Actions are validated JSON objects (see [ActionValidator]); they never leave this computer. */
data class ConfigKey(
    val id: String,
    val slot: Int,
    val label: String,
    val glyph: String? = null,
    val background: String? = null,
    val foreground: String? = null,
    /** v1.3 named icon as written by the user. */
    val icon: String? = null,
    /** Image source as written (path or `app:<name>`), [JsonNull] = no automatic icon, null = absent. */
    val image: JsonElement? = null,
    val action: JsonObject? = null,
    val holdAction: JsonObject? = null,
    val doubleAction: JsonObject? = null,
    /** v1.4 toggle key, as written (validated; typed by `live.toggleConfigOf`). */
    val toggle: JsonObject? = null,
    /** v1.4 live key, as written (validated; typed by `live.liveConfigOf`). */
    val live: JsonObject? = null,
    val folder: String? = null,
    val back: Boolean = false,
)

data class ConfigPage(val id: String, val name: String, val keys: List<ConfigKey>, val hidden: Boolean = false)

data class ProfileConfig(
    val name: String,
    val columns: Int,
    val rows: Int,
    val pages: List<ConfigPage>,
    /** v1.2 Touch strip block, raw (phase 3). */
    val touchStrip: JsonElement? = null,
    /** v1.4 follow-the-frontmost-app block, raw (phase 3). */
    val followApps: JsonElement? = null,
    /** v1.4 snippet library, raw (phase 4). */
    val snippets: JsonElement? = null,
) {
    fun findKey(keyId: String): ConfigKey? = pages.firstNotNullOfOrNull { page -> page.keys.firstOrNull { it.id == keyId } }

    val keyIds: Set<String> get() = pages.flatMapTo(mutableSetOf()) { page -> page.keys.map { it.id } }
}

sealed interface ConfigResult {
    data class Ok(val config: ProfileConfig) : ConfigResult

    data class Invalid(val errors: List<ValidationError>) : ConfigResult
}

private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val COLOR = Regex("^#[0-9A-Fa-f]{6}$")
private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")
private const val APP_IMAGE_PREFIX = "app:"
private const val MAX_IMAGE_PATH = 1024
private const val MAX_IMAGE_APP = 256

/** `JSON.parse` + [validateProfileConfig]. */
fun parseConfigText(text: String, actions: ActionValidator = StructuralActionValidator): ConfigResult {
    val json = try {
        Json.parseToJsonElement(text)
    } catch (e: SerializationException) {
        return ConfigResult.Invalid(listOf(ValidationError("$", "invalid JSON: ${e.message}")))
    }
    return validateProfileConfig(json, actions)
}

/** Pure port of `validateProfileConfig` (the phase-1 parts). Lengths are UTF-16 units, as in JS. */
fun validateProfileConfig(input: JsonElement, actions: ActionValidator = StructuralActionValidator): ConfigResult {
    if (input !is JsonObject) return ConfigResult.Invalid(listOf(ValidationError("$", "profile must be a JSON object")))
    val errors = mutableListOf<ValidationError>()
    fun err(path: String, message: String) {
        errors += ValidationError(path, message)
    }

    val name = input["name"]?.stringValue()
    if (name == null || name.isBlank() || name.length > ProfileLimits.MAX_PROFILE_NAME) {
        err("name", "must be a non-empty string of at most ${ProfileLimits.MAX_PROFILE_NAME} chars")
    }
    val columns = input["columns"]?.integerValue()?.takeIf { it in ProfileLimits.MIN_COLUMNS..ProfileLimits.MAX_COLUMNS }?.toInt()
    val rows = input["rows"]?.integerValue()?.takeIf { it in ProfileLimits.MIN_ROWS..ProfileLimits.MAX_ROWS }?.toInt()
    if (columns == null) err("columns", "must be an integer ${ProfileLimits.MIN_COLUMNS}..${ProfileLimits.MAX_COLUMNS}")
    if (rows == null) err("rows", "must be an integer ${ProfileLimits.MIN_ROWS}..${ProfileLimits.MAX_ROWS}")
    // Slot checks are meaningless without a valid grid; stop here so errors stay readable.
    if (columns == null || rows == null) return ConfigResult.Invalid(errors)
    val slotCount = columns * rows

    val pagesRaw = input["pages"] as? JsonArray
    if (pagesRaw == null || pagesRaw.size < ProfileLimits.MIN_PAGES || pagesRaw.size > ProfileLimits.MAX_PAGES) {
        err("pages", "must be an array of ${ProfileLimits.MIN_PAGES}..${ProfileLimits.MAX_PAGES} pages")
        return ConfigResult.Invalid(errors)
    }

    val pageIds = mutableSetOf<String>()
    val keyIds = mutableSetOf<String>()
    val pages = mutableListOf<ConfigPage>()
    val folderRefs = mutableListOf<Pair<String, String>>() // path, page id
    val backKeys = mutableListOf<Pair<String, Int>>() // path, page index
    val snippetRefs = mutableListOf<Pair<String, String>>() // path, snippet id

    pagesRaw.forEachIndexed pages@{ p, pageRaw ->
        val pagePath = "pages[$p]"
        if (pageRaw !is JsonObject) return@pages err(pagePath, "must be an object")
        val pageId = pageRaw["id"]?.stringValue()
        when {
            pageId == null || !ID.matches(pageId) -> err("$pagePath.id", "must match [A-Za-z0-9_-]{1,64}")
            !pageIds.add(pageId) -> err("$pagePath.id", "duplicate page id \"$pageId\"")
        }
        val pageName = pageRaw["name"]?.stringValue()
        if (pageName == null || pageName.isBlank() || pageName.length > ProfileLimits.MAX_PAGE_NAME) {
            err("$pagePath.name", "must be a non-empty string of at most ${ProfileLimits.MAX_PAGE_NAME} chars")
        }
        val hidden = pageRaw["hidden"]
        if (hidden != null && hidden.booleanValue() == null) err("$pagePath.hidden", "must be true or false")
        val keysRaw = pageRaw["keys"] as? JsonArray
        if (keysRaw == null || keysRaw.size > slotCount) {
            return@pages err("$pagePath.keys", "must be an array of at most $slotCount keys (columns × rows)")
        }

        val slots = mutableSetOf<Int>()
        val keys = mutableListOf<ConfigKey>()
        keysRaw.forEachIndexed { k, keyRaw ->
            val keyPath = "$pagePath.keys[$k]"
            val key = validateKey(keyRaw, keyPath, slotCount, slots, keyIds, errors, actions) ?: return@forEachIndexed
            keys += key
            key.folder?.let { folderRefs += "$keyPath.folder" to it }
            if (key.back) backKeys += "$keyPath.back" to p
            for ((field, action) in listOf("action" to key.action, "holdAction" to key.holdAction, "doubleAction" to key.doubleAction)) {
                snippetIds(action).forEach { snippetRefs += "$keyPath.$field" to it }
            }
        }
        pages += ConfigPage(pageId.toString(), pageName.toString(), keys, hidden = hidden?.booleanValue() == true)
    }

    // v1.4 folders: a folder key opens a hidden page of this profile; back keys only on hidden pages;
    // at least one page stays visible.
    val hiddenIds = pages.filter { it.hidden }.map { it.id }.toSet()
    for ((path, page) in folderRefs) {
        if (page !in hiddenIds) err(path, "must be the id of a hidden page of this profile (add \"hidden\": true to page \"${page.take(64)}\")")
    }
    for ((path, index) in backKeys) {
        if (pages.getOrNull(index)?.hidden != true) err(path, "back keys are only allowed on hidden (folder) pages")
    }
    if (pages.isNotEmpty() && pages.all { it.hidden }) err("pages", "at least one page must not be hidden")

    // Phase-3/4 blocks: kept raw; only the references this loader can check are checked.
    // Phase 4 (CLIPBOARD): the library is validated as config.ts does (snippets/SnippetLibrary.kt).
    val snippets = input["snippets"]
    val library = snippets?.let { dev.youdroid.mobideck.desktop.server.snippets.validateSnippets(it, "snippets", errors) }
    if (snippets == null || library != null) {
        val known = library.orEmpty().map { it.id }.toSet()
        for ((path, id) in snippetRefs) {
            if (id !in known) err(path, "snippet \"$id\" is not in the profile's \"snippets\" list")
        }
    }
    // Phase 3 (STRIP-FOLLOW): the typed blocks live in strip/ and follow/; here they are only validated.
    input["touchStrip"]?.let { validateStripConfig(it, "touchStrip", errors, actions) }
    input["followApps"]?.let { validateFollowApps(it, "followApps", pageIds, errors) }

    if (errors.isNotEmpty()) return ConfigResult.Invalid(errors)
    return ConfigResult.Ok(ProfileConfig(name!!, columns, rows, pages, input["touchStrip"], input["followApps"], snippets))
}

private fun validateKey(
    keyRaw: JsonElement,
    path: String,
    slotCount: Int,
    slots: MutableSet<Int>,
    keyIds: MutableSet<String>,
    errors: MutableList<ValidationError>,
    actions: ActionValidator,
): ConfigKey? {
    val before = errors.size
    fun err(field: String, message: String) {
        errors += ValidationError("$path.$field", message)
    }
    if (keyRaw !is JsonObject) {
        errors += ValidationError(path, "must be an object")
        return null
    }
    val id = keyRaw["id"]?.stringValue()
    when {
        id == null || !ID.matches(id) -> err("id", "must match [A-Za-z0-9_-]{1,64}")
        !keyIds.add(id) -> err("id", "duplicate key id \"$id\" (ids must be unique across the whole profile)")
    }

    val slot = keyRaw["slot"]?.integerValue()?.takeIf { it in 0 until slotCount }?.toInt()
    when {
        slot == null -> err("slot", "must be an integer 0..${slotCount - 1}")
        !slots.add(slot) -> err("slot", "slot $slot is already used on this page")
    }

    val label = keyRaw["label"]?.stringValue()
    if (label == null || label.length > ProfileLimits.MAX_LABEL) err("label", "must be a string of at most ${ProfileLimits.MAX_LABEL} chars (may be \"\")")

    val glyphRaw = keyRaw["glyph"]
    val glyph = glyphRaw?.stringValue()
    if (glyphRaw != null && (glyph == null || glyph.isEmpty() || glyph.length > ProfileLimits.MAX_GLYPH)) {
        err("glyph", "must be a string of 1..${ProfileLimits.MAX_GLYPH} chars (UTF-16 units)")
    }
    for (field in listOf("background", "foreground")) {
        val colour = keyRaw[field] ?: continue
        if (colour.stringValue()?.let(COLOR::matches) != true) err(field, "must be a #RRGGBB hex colour")
    }

    val iconRaw = keyRaw["icon"]
    val icon = iconRaw?.stringValue()
    if (iconRaw != null && (icon == null || !isIconName(icon))) {
        err("icon", "must be one of the icon names (${ICON_NAMES.size} names, e.g. \"play-pause\", \"globe\"; see PROTOCOL.md v1.3)")
    }

    val image = keyRaw["image"]
    image?.let(::checkImageSpec)?.let { err("image", it) }

    // v1.4: exactly one of action / toggle / folder / back (live may add an action).
    val folderRaw = keyRaw["folder"]
    val folder = folderRaw?.stringValue()
    if (folderRaw != null && (folder == null || !ID.matches(folder))) err("folder", "must be a page id ([A-Za-z0-9_-]{1,64})")
    val back = keyRaw["back"]
    if (back != null && back.booleanValue() != true) err("back", "must be true (or left out)")
    // KEYSTATE-LIVE: the typed blocks live in `live/`; the key keeps them as written (unknown keys survive).
    keyRaw["toggle"]?.let { validateToggleConfig(it, "$path.toggle", errors, actions) }
    keyRaw["live"]?.let { validateLiveConfig(it, "$path.live", errors) }
    val toggle = keyRaw["toggle"] as? JsonObject
    val live = keyRaw["live"] as? JsonObject
    val kinds = listOf("action", "toggle", "folder", "back").filter { keyRaw[it] != null }
    if (kinds.size > 1) {
        err(kinds[1], "cannot be combined with \"${kinds[0]}\" on one key")
    } else if (kinds.isEmpty() && keyRaw["live"] == null) {
        err("action", "is required (or make the key a \"toggle\", \"live\", \"folder\" or \"back\" key)")
    }
    if ((folderRaw != null || back != null) && keyRaw["live"] != null) err("live", "cannot be combined with \"folder\" / \"back\"")

    val action = keyRaw["action"]?.let { actions.validate(it, "$path.action", errors) }
    val gestureActions = mutableMapOf<String, JsonObject>()
    for (field in listOf("holdAction", "doubleAction")) {
        val raw = keyRaw[field] ?: continue
        if (folderRaw != null || back != null) {
            err(field, "folder and back keys cannot have gesture actions")
            continue
        }
        actions.validate(raw, "$path.$field", errors)?.let { gestureActions[field] = it }
    }

    if (errors.size != before) return null
    return ConfigKey(
        id = id!!,
        slot = slot!!,
        label = label!!,
        glyph = glyph,
        background = keyRaw["background"]?.stringValue(),
        foreground = keyRaw["foreground"]?.stringValue(),
        icon = icon,
        image = image,
        action = action,
        holdAction = gestureActions["holdAction"],
        doubleAction = gestureActions["doubleAction"],
        toggle = toggle,
        live = live,
        folder = folder,
        back = back != null,
    )
}

/** Shape-only check of an `image` field. Reference: `checkImageSpec` in images/source.ts. */
fun checkImageSpec(image: JsonElement): String? {
    val expected = "must be a file path, \"$APP_IMAGE_PREFIX<application>\" or null"
    if (image is JsonNull) return null
    val text = image.stringValue()
    if (text == null || text.isBlank()) return expected
    if (CONTROL_CHARS.containsMatchIn(text)) return "$expected (no control characters)"
    if (text.startsWith(APP_IMAGE_PREFIX)) {
        val app = text.removePrefix(APP_IMAGE_PREFIX).trim()
        if (app.isEmpty() || app.length > MAX_IMAGE_APP) return "\"$APP_IMAGE_PREFIX\" must be followed by an application name of 1..$MAX_IMAGE_APP chars"
        return null
    }
    if (text.length > MAX_IMAGE_PATH) return "path must be at most $MAX_IMAGE_PATH chars"
    return null
}

/** Snippet ids referenced anywhere inside an action (multi steps, platform variants). */
private fun snippetIds(action: JsonObject?): List<String> {
    if (action == null) return emptyList()
    return when (action.str("type")) {
        null -> snippetIds(action.obj("mac")) + snippetIds(action.obj("windows"))
        "multi" -> (action["actions"] as? JsonArray).orEmpty().flatMap { snippetIds(it as? JsonObject) }
        "snippet" -> listOfNotNull(action.str("snippet"))
        else -> emptyList()
    }
}

fun formatConfigErrors(errors: List<ValidationError>): String = dev.youdroid.mobideck.desktop.server.storage.formatErrors(errors)
