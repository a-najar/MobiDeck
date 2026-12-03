package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ConfigPage
import dev.youdroid.mobideck.desktop.server.deck.ICON_NAMES
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.deck.keyIcon
import dev.youdroid.mobideck.desktop.server.editor.AppChoice
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.editor.fitText
import dev.youdroid.mobideck.desktop.server.editor.slugify
import dev.youdroid.mobideck.desktop.server.images.KeyImage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Pure presentation rules of the deck editor. References: desktop-companion/app/renderer/renderer.ts
// (grid, page toolbar, key popover, drag-and-drop, icon chooser) and renderer/folders.ts (folders).

/** One page tab of the editor. Folder pages ([hidden]) are reached through their folder key. */
data class PageTab(val id: String, val name: String, val hidden: Boolean)

/** One cell of the editor's key grid; [keyId] null = an empty slot (a drop / add target). */
data class KeyCell(
    val slot: Int,
    val keyId: String? = null,
    val label: String = "",
    /** A v1.3 icon name (explicit or derived from the action), for `deckSymbol`. */
    val icon: String? = null,
    val glyph: String? = null,
    /** "#RRGGBB" user colour (the key's accent bar), or null. */
    val background: String? = null,
    /** The page this folder key opens, or null. */
    val folder: String? = null,
    val back: Boolean = false,
    /** The key's picture (file or app icon), once loaded; it wins over [icon] like on the phone. */
    val image: KeyImage? = null,
    /** Small marks: "3×" (multi-step), "H" (hold), "2×" (double-tap); renderer.ts `keyBadges`. */
    val marks: String? = null,
)

/** The page tabs, visible pages first in file order, then folder pages. Pure. */
fun pageTabs(config: ProfileConfig): List<PageTab> =
    config.pages.map { PageTab(it.id, it.name, it.hidden) }.sortedBy { it.hidden }

/**
 * Every slot of [pageId]'s grid (columns × rows), empty ones included. [imageFor] gives a key's
 * loaded picture (the view model loads them through `ImagesApi`). Pure.
 */
fun keyCells(
    config: ProfileConfig,
    pageId: String,
    platform: Platform,
    imageFor: (ConfigKey) -> KeyImage? = { null },
): List<KeyCell> {
    val page = config.pages.firstOrNull { it.id == pageId } ?: return emptyList()
    val bySlot = page.keys.associateBy { it.slot }
    return (0 until config.columns * config.rows).map { slot ->
        val key = bySlot[slot] ?: return@map KeyCell(slot)
        KeyCell(
            slot = slot,
            keyId = key.id,
            label = key.label,
            icon = keyIcon(key, platform),
            glyph = key.glyph,
            background = key.background,
            folder = key.folder,
            back = key.back,
            image = imageFor(key),
            marks = keyMarks(key, platform),
        )
    }
}

/** renderer.ts `keyBadges`: "3× H 2×", or null for a plain key. */
fun keyMarks(key: ConfigKey, platform: Platform): String? {
    val marks = buildList {
        stepCount(key.action, platform)?.let { add("$it×") }
        if (key.holdAction != null) add("H")
        if (key.doubleAction != null) add("2×")
    }
    return marks.takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/** The number of steps of a multi-step [action] on [platform] (pauses included), or null. */
fun stepCount(action: JsonObject?, platform: Platform): Int? {
    if (action == null) return null
    val type = (action["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (type == null) {
        val side = when (platform) {
            Platform.Mac -> "mac"
            Platform.Windows -> "windows"
            Platform.Unsupported -> return null
        }
        return stepCount(action[side] as? JsonObject, platform)
    }
    return if (type == "multi") (action["actions"] as? JsonArray)?.size else null
}

// ---- folders (renderer/folders.ts) ----------------------------------------------------------------

/** The folder key that opens [pageId] (the first one, if several do), with its page. */
fun folderKeyFor(config: ProfileConfig, pageId: String): Pair<ConfigPage, ConfigKey>? {
    for (page in config.pages) {
        val key = page.keys.firstOrNull { it.folder == pageId }
        if (key != null) return page to key
    }
    return null
}

/** "Main › Tools › Git": where a folder page lives (stops at 9 levels or a cycle). */
fun folderPath(config: ProfileConfig, pageId: String): List<String> {
    val names = ArrayDeque<String>()
    val seen = mutableSetOf<String>()
    var id: String? = pageId
    while (id != null && id !in seen && names.size < MAX_FOLDER_DEPTH) {
        seen += id
        val page = config.pages.firstOrNull { it.id == id } ?: break
        names.addFirst(page.name)
        id = if (page.hidden) folderKeyFor(config, page.id)?.first?.id else null
    }
    return names.toList()
}

/** The page a folder's back arrow leads to (the page holding its folder key), or null. */
fun parentPageOf(config: ProfileConfig, pageId: String): String? {
    val page = config.pages.firstOrNull { it.id == pageId } ?: return null
    if (!page.hidden) return null
    return folderKeyFor(config, pageId)?.first?.id
}

/** The visible page a folder page belongs to (its root), for the tab highlight. */
fun rootPageOf(config: ProfileConfig, pageId: String): String? {
    val seen = mutableSetOf<String>()
    var id: String = pageId
    while (id !in seen) {
        seen += id
        val page = config.pages.firstOrNull { it.id == id } ?: return null
        if (!page.hidden) return page.id
        id = folderKeyFor(config, id)?.first?.id ?: return null
    }
    return null
}

/** What a key's inspector subtitle says for navigation keys, or null for normal keys. */
fun navigationKind(key: ConfigKey): String? = when {
    key.folder != null -> "Opens a folder on the phone"
    key.back -> "Leaves the folder on the phone"
    else -> null
}

private const val MAX_FOLDER_DEPTH = 9

// ---- page toolbar ----------------------------------------------------------------------------

/** What the toolbar above the grid offers for the current page. */
data class PageToolbar(
    /** "3 of 8 keys · 4 × 2". */
    val info: String,
    val canAddPage: Boolean,
    val canAddFolder: Boolean,
    val isFolder: Boolean,
    val canDeletePage: Boolean,
    /** Why the page / folder can't be deleted, or null. */
    val deleteHint: String?,
    /** The key that opens this folder page (the one [ProfileEdit.RemoveFolder] removes). */
    val folderKeyId: String? = null,
)

/** renderer.ts `renderDeck` / folders.ts `renderFolderAndFollow` button states. Pure. */
fun pageToolbar(config: ProfileConfig, pageId: String): PageToolbar {
    val page = config.pages.first { it.id == pageId }
    val slots = config.columns * config.rows
    val roomForPage = config.pages.size < ProfileLimits.MAX_PAGES
    val info = "${page.keys.size} of $slots keys · ${config.columns} × ${config.rows}"
    if (page.hidden) {
        val owner = folderKeyFor(config, page.id)
        val hint = when {
            owner == null -> "No folder key opens this page; remove it in profile.json."
            page.keys.any { !it.back } -> "Move or remove the keys in this folder first."
            else -> null
        }
        return PageToolbar(info, roomForPage, roomForPage, isFolder = true, canDeletePage = hint == null, deleteHint = hint, folderKeyId = owner?.second?.id)
    }
    val visible = config.pages.count { !it.hidden }
    val hint = when {
        page.keys.isNotEmpty() -> "Only empty pages can be deleted."
        visible <= 1 -> "A deck needs at least one page."
        else -> null
    }
    return PageToolbar(info, roomForPage, roomForPage, isFolder = false, canDeletePage = hint == null, deleteHint = hint)
}

// ---- drag and drop -------------------------------------------------------------------------

/** Where a dragged key was let go: a grid cell of [pageId]; [cell] says what is there now. */
data class DropTarget(val pageId: String, val cell: KeyCell)

/**
 * The edit a drop makes (renderer.ts `slotButton` drop + folders.ts `dropOnFolder`), or null when
 * the drop does nothing: onto a folder key → into that folder; onto another cell → that slot
 * (swapping with its key); onto itself → nothing.
 */
fun dropEdit(keyId: String, target: DropTarget): ProfileEdit.MoveKey? {
    val cell = target.cell
    return when {
        cell.keyId == keyId -> null
        cell.folder != null -> ProfileEdit.MoveKey(keyId, cell.folder)
        else -> ProfileEdit.MoveKey(keyId, target.pageId, cell.slot)
    }
}

/**
 * The slot under the point ([x], [y]) of a grid of [columns] × [rows] square cells of side [cell]
 * with [gap] between them (all in the same unit, grid-local), or null outside the grid. A point in
 * a gap belongs to the cell before it, so a drop never falls through.
 */
fun slotAt(x: Float, y: Float, columns: Int, rows: Int, cell: Float, gap: Float): Int? {
    if (x < 0f || y < 0f || cell <= 0f) return null
    val column = (x / (cell + gap)).toInt()
    val row = (y / (cell + gap)).toInt()
    if (column >= columns || row >= rows) return null
    return row * columns + column
}

// ---- action picker seam ---------------------------------------------------------------------

/** What the action picker is choosing for. The ACTIONS picker gets one and answers [PickResult]. */
sealed interface ActionPickTarget {
    /** A new key on [pageId], in [slot] (null = first free slot). */
    data class AddKey(val pageId: String, val slot: Int? = null) : ActionPickTarget

    /** What [keyId]'s [gesture] runs (tap = "Change…", hold / double = "Hold / 2×…"). */
    data class KeyAction(val keyId: String, val gesture: KeyGesture) : ActionPickTarget
}

/**
 * Where the editor sends "Add action or app…", "Change…" and "Steps…" when the full ACTIONS picker
 * is plugged in (`AppViewModels` wires it to `KeyActions`). Without one the editor shows its stand-in
 * [QuickPicker].
 */
interface ActionPickerHost {
    /** Open the picker for [target]; [keyLabel] / [isApp] describe the key a `KeyAction` changes. */
    fun pick(target: ActionPickTarget, keyLabel: String, isApp: Boolean)

    /** Open the multi-step editor for [keyId]'s [gesture]. */
    fun editSteps(keyId: String, gesture: KeyGesture)
}

/** True when [action] opens an app (directly or in a per-platform variant): its picker opens on Apps. Pure. */
fun opensApp(action: JsonObject?): Boolean {
    if (action == null) return false
    fun JsonObject.type() = (this["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (action.type() == "openApp") return true
    return listOf("mac", "windows", "linux").any { (action[it] as? JsonObject)?.type() == "openApp" }
}

/** What the picker chose. */
sealed interface PickResult {
    /** A catalogue-built key (`ActionCatalog.build`). */
    data class Key(val key: NewKey) : PickResult

    /** An installed application. */
    data class App(val app: AppChoice) : PickResult

    /** A built action (the multi-step editor's `assembleSteps`), with an optional new label. */
    data class Action(val action: JsonObject, val label: String? = null) : PickResult
}

/** The edit that saves [result] for [target], or null when the combination is not possible. Pure. */
fun pickEdit(target: ActionPickTarget, result: PickResult): ProfileEdit? = when (target) {
    is ActionPickTarget.AddKey -> when (result) {
        is PickResult.Key -> ProfileEdit.AddKey(target.pageId, result.key, target.slot)
        is PickResult.App -> ProfileEdit.AddApp(target.pageId, result.app, target.slot)
        is PickResult.Action -> {
            val label = fitText(result.label.orEmpty(), ProfileLimits.MAX_LABEL).ifEmpty { "Steps" }
            ProfileEdit.AddKey(target.pageId, NewKey(idBase = "multi-${slugify(label, "steps")}", label = label, action = result.action), target.slot)
        }
    }
    is ActionPickTarget.KeyAction -> when (target.gesture) {
        KeyGesture.Tap -> when (result) {
            is PickResult.Key -> ProfileEdit.ReplaceAction(target.keyId, result.key)
            is PickResult.App -> ProfileEdit.SetApp(target.keyId, result.app)
            is PickResult.Action -> ProfileEdit.SetGestureAction(target.keyId, KeyGesture.Tap, result.action, result.label)
        }
        KeyGesture.Hold, KeyGesture.Double -> when (result) {
            is PickResult.Key -> result.key.action?.let { ProfileEdit.SetGestureAction(target.keyId, target.gesture, it) }
            is PickResult.App -> null
            is PickResult.Action -> ProfileEdit.SetGestureAction(target.keyId, target.gesture, result.action)
        }
    }
}

/** The picker's title: renderer.ts `pickerTitle`. */
fun pickerTitle(target: ActionPickTarget, keyLabel: String?): String = when (target) {
    is ActionPickTarget.AddKey -> if (target.slot != null) "Add to key ${target.slot + 1}" else "Add a key"
    is ActionPickTarget.KeyAction -> {
        val name = keyLabel?.ifBlank { null }?.let { "“$it”" } ?: "this key"
        when (target.gesture) {
            KeyGesture.Tap -> "Change $name"
            KeyGesture.Hold -> "Hold $name"
            KeyGesture.Double -> "Double-tap $name"
        }
    }
}

/** Installed apps whose name contains [query] (case-insensitive). */
fun filterApps(apps: List<InstalledApp>, query: String): List<InstalledApp> {
    val q = query.trim()
    return if (q.isEmpty()) apps else apps.filter { it.name.contains(q, ignoreCase = true) }
}

// ---- icons and colours -------------------------------------------------------------------------

/** The icon chooser's names matching [query] (renderer.ts `renderIconGrid`). */
fun iconChoices(query: String): List<String> {
    val q = query.trim().lowercase()
    return if (q.isEmpty()) ICON_NAMES else ICON_NAMES.filter { q in it }
}

/**
 * The colours the inspector offers for a key's accent bar. User content (written to profile.json),
 * not styling: muted mid-tones that read on the dark key face.
 */
val KEY_COLOURS: List<String> = listOf(
    "#1E3A5F", "#2F6FDB", "#1F8A70", "#5B8C2A", "#C99A2E", "#D9622B", "#C2414B", "#A23B8F", "#6E56CF", "#5F6B7A",
)

/** A colour field's input → "#RRGGBB" (upper case), or null when it is not a colour. */
fun normaliseColour(input: String): String? {
    val hex = input.trim().removePrefix("#")
    if (hex.length != 6 || hex.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null
    return "#" + hex.uppercase()
}
