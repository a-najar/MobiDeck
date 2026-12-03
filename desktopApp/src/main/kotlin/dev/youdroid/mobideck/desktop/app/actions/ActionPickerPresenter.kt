package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalogView
import dev.youdroid.mobideck.desktop.server.catalog.ActionCategoryId
import dev.youdroid.mobideck.desktop.server.catalog.ActionEntryView
import dev.youdroid.mobideck.desktop.server.catalog.ActionForm
import dev.youdroid.mobideck.desktop.server.catalog.ActionParams
import dev.youdroid.mobideck.desktop.server.catalog.PickedPath
import dev.youdroid.mobideck.desktop.server.catalog.ShortcutText
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.fitText
import java.net.URI
import java.util.Locale

// Pure presentation rules of the action picker. Reference: the picker parts of
// desktop-companion/app/renderer/renderer.ts (titles, filtering, the form's label suggestion and
// its quick checks; the companion checks everything again).

/** What the picker is choosing for. */
sealed interface PickTarget {
    /** A new key on [pageId] ([slot] null = first free slot). */
    data class AddKey(val pageId: String, val slot: Int? = null) : PickTarget

    /** Replace what an existing key does (keeps its place and colours). */
    data class Change(val keyId: String, val label: String) : PickTarget

    /** A key's hold / double-tap action (a single action; the steps editor makes more). */
    data class Gesture(val keyId: String, val label: String, val gesture: KeyGesture) : PickTarget

    /** One step for the open multi-step editor. */
    data object Step : PickTarget
}

enum class PickerTab(val title: String) { Apps("Apps"), Actions("Actions") }

/** One snippet of the profile's library, for the snippet form. */
data class SnippetChoice(val id: String, val name: String)

/** One group of the Actions tab. [entries] keep unavailable rows (shown dimmed, not selectable). */
data class ActionGroup(val id: String, val name: String, val entries: List<ActionEntryView>, val warning: String? = null)

object ActionPickerPresenter {
    const val SEQUENCE_ENTRY_ID = "multi-step"
    private const val SEQUENCE_WORDS = "multiple steps sequence macro"
    const val SHELL_WARNING = "Runs a command with your account’s full permissions. Only add commands you understand."
    private val SCHEME = Regex("^[a-z][a-z0-9+.-]*:", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")
    private val PATH_SEPARATORS = Regex("[\\\\/]")
    private val APP_SUFFIX = Regex("\\.app$", RegexOption.IGNORE_CASE)

    val GESTURE_NAMES = mapOf(KeyGesture.Tap to "Tap", KeyGesture.Hold to "Hold", KeyGesture.Double to "Double-tap")

    fun title(target: PickTarget): String = when (target) {
        is PickTarget.AddKey -> "Add a key"
        is PickTarget.Change -> "Change “${target.label}”"
        is PickTarget.Gesture -> "${GESTURE_NAMES.getValue(target.gesture)} on “${target.label}”"
        PickTarget.Step -> "Add a step"
    }

    fun submitLabel(target: PickTarget?): String = if (target is PickTarget.Change || target is PickTarget.Gesture) "Save" else "Add"

    fun platformName(platform: Platform): String = when (platform) {
        Platform.Mac -> "macOS"
        Platform.Windows -> "Windows"
        Platform.Unsupported -> "this computer"
    }

    /** Apps whose name contains [query] (case-insensitive). */
    fun filterApps(apps: List<InstalledApp>, query: String): List<InstalledApp> {
        val needle = query.trim().lowercase(Locale.ROOT)
        return apps.filter { it.name.lowercase(Locale.ROOT).contains(needle) }
    }

    fun appsStatus(apps: List<InstalledApp>?, shown: Int): String = when {
        apps == null -> "Looking for apps…"
        shown == 0 -> "No apps match."
        else -> "$shown app${if (shown == 1) "" else "s"}"
    }

    /**
     * The Actions tab: categories with entries matching [query] (name, hint or category name), the
     * shell warning on Advanced, and a "Sequences" group (Multiple steps…) when adding a key.
     */
    fun groups(view: ActionCatalogView?, query: String, target: PickTarget?): List<ActionGroup> {
        if (view == null) return emptyList()
        val needle = query.trim().lowercase(Locale.ROOT)
        fun matches(entry: ActionEntryView, category: String) = needle.isEmpty() ||
            entry.name.lowercase(Locale.ROOT).contains(needle) ||
            entry.hint.orEmpty().lowercase(Locale.ROOT).contains(needle) ||
            category.lowercase(Locale.ROOT).contains(needle)
        val groups = view.categories.mapNotNull { category ->
            val entries = category.entries.filter { matches(it, category.name) }
            if (entries.isEmpty()) {
                null
            } else {
                ActionGroup(category.id.name, category.name, entries, SHELL_WARNING.takeIf { category.id == ActionCategoryId.Advanced })
            }
        }
        if (target !is PickTarget.AddKey || (needle.isNotEmpty() && !SEQUENCE_WORDS.contains(needle))) return groups
        val sequence = ActionEntryView(SEQUENCE_ENTRY_ID, "Multiple steps…", "layers", "Steps", ActionForm.None, "One key, several actions", available = true)
        return groups + ActionGroup("Sequences", "Sequences", listOf(sequence))
    }

    /** "Not available on macOS" for unavailable rows, else the entry's hint. */
    fun hintFor(entry: ActionEntryView, platform: Platform): String? =
        if (entry.available) entry.hint else "Not available on ${platformName(platform)}"

    /** The label the form suggests from what was entered so far. */
    fun suggestLabel(form: ActionFormUi, platform: Platform): String = when (form.entry.form) {
        ActionForm.Shortcut -> form.keys?.let { ShortcutText.format(it, platform) } ?: form.entry.defaultLabel
        ActionForm.Text -> form.text.trim().lines().firstOrNull()?.trim()?.ifEmpty { null } ?: form.entry.defaultLabel
        ActionForm.Url -> hostOf(form.url) ?: form.entry.defaultLabel
        ActionForm.Path -> form.picked?.let { baseName(it.path).replace(APP_SUFFIX, "") } ?: form.entry.defaultLabel
        ActionForm.Shell -> form.command.trim().split(WHITESPACE).firstOrNull()?.split(PATH_SEPARATORS)?.lastOrNull()?.ifEmpty { null } ?: form.entry.defaultLabel
        ActionForm.Snippet -> form.snippets.firstOrNull { it.id == form.snippet }?.name ?: form.entry.defaultLabel
        ActionForm.Clip -> form.clip.toIntOrNull()?.let { "Clip $it" } ?: form.entry.defaultLabel
        ActionForm.None, ActionForm.Media, ActionForm.Peer -> form.entry.defaultLabel
    }

    fun fitLabel(text: String, max: Int): String = fitText(text, max)

    /** The catalogue parameters the form sends (the label is added when it isn't empty). */
    fun params(form: ActionFormUi): ActionParams {
        val label = form.label.trim().ifEmpty { null }
        return when (form.entry.form) {
            ActionForm.None, ActionForm.Peer -> ActionParams(label = label)
            ActionForm.Media -> ActionParams(label = label, player = form.player)
            ActionForm.Shortcut -> ActionParams(label = label, keys = form.keys)
            ActionForm.Text -> ActionParams(label = label, text = form.text)
            ActionForm.Url -> ActionParams(label = label, url = form.url)
            ActionForm.Path -> ActionParams(label = label, path = form.picked?.path)
            ActionForm.Shell -> ActionParams(label = label, command = form.command)
            ActionForm.Snippet -> ActionParams(label = label, snippet = form.snippet)
            ActionForm.Clip -> ActionParams(label = label, clip = form.clip.trim())
        }
    }

    /** Quick checks for a friendlier message; the catalogue checks everything again. */
    fun missing(form: ActionFormUi): String? = when (form.entry.form) {
        ActionForm.Shortcut -> "Click the box and press the shortcut first.".takeIf { form.keys == null }
        ActionForm.Text -> "Enter the text to type.".takeIf { form.text.isBlank() }
        ActionForm.Url -> "Enter a web address.".takeIf { form.url.isBlank() }
        ActionForm.Path -> "Choose a file or folder first.".takeIf { form.picked == null }
        ActionForm.Shell -> "Enter a command.".takeIf { form.command.isBlank() }
        ActionForm.Snippet -> when {
            form.snippets.isEmpty() -> "This deck has no snippets yet. Add one to profile.json’s “snippets” first."
            form.snippet == null -> "Choose a snippet."
            else -> null
        }
        ActionForm.None, ActionForm.Media, ActionForm.Clip, ActionForm.Peer -> null
    }

    private fun hostOf(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val withScheme = if (SCHEME.containsMatchIn(text)) text else "https://$text"
        return runCatching { URI(withScheme).host }.getOrNull()?.removePrefix("www.")?.ifEmpty { null }
    }

    private fun baseName(path: String): String = path.split(PATH_SEPARATORS).lastOrNull { it.isNotEmpty() } ?: path
}

/** The form shown after choosing an entry. Every form also has a label field. */
data class ActionFormUi(
    val entry: ActionEntryView,
    val label: String = "",
    /** True once the user typed a label: suggestions stop replacing it. */
    val labelEdited: Boolean = false,
    val keys: List<String>? = null,
    /** What the shortcut box shows while recording ("⌘⇧…"), or null. */
    val pendingKeys: String? = null,
    val recorderMessage: String? = null,
    val text: String = "",
    val url: String = "",
    val command: String = "",
    /** macOS player; null = whatever is playing. */
    val player: String? = null,
    val players: List<String> = emptyList(),
    val picked: PickedPath? = null,
    val snippet: String? = null,
    val snippets: List<SnippetChoice> = emptyList(),
    /** 1-based clipboard item, as typed. */
    val clip: String = "1",
    val clipMax: Int = 20,
)
