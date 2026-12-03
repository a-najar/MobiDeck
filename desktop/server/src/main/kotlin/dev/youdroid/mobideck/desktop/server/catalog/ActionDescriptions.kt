package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.deriveIcon
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * One-line descriptions of actions for the editor ("Shortcut · ⌘C", "Open website · example.com").
 * The window only ever sees these, never the action itself. PURE. Reference: `describeAction` and
 * `stepViews` in desktop-companion/src/multi-step.ts.
 */
object ActionDescriptions {
    private const val DETAIL_MAX = 48
    private val WHITESPACE = Regex("\\s+")
    private val PATH_SEPARATORS = Regex("[\\\\/]+")
    private val APP_SUFFIX = Regex("\\.(app|lnk)$", RegexOption.IGNORE_CASE)

    private val MEDIA_NAMES = mapOf(
        "playPause" to "Play/Pause",
        "next" to "Next track",
        "previous" to "Previous track",
        "volumeUp" to "Volume up",
        "volumeDown" to "Volume down",
        "mute" to "Mute",
    )

    private val MEETING_NAMES = mapOf(
        "toggleMute" to "Meeting: mute",
        "toggleVideo" to "Meeting: camera",
        "raiseHand" to "Meeting: raise hand",
        "leave" to "Meeting: leave",
    )

    fun describe(action: JsonObject, platform: Platform): ActionSummary {
        val shortcutPlatform = if (platform == Platform.Windows) Platform.Windows else Platform.Mac
        val icon = deriveIcon(action, platform)
        return when (action.string("type")) {
            null -> {
                val chosen = when (platform) {
                    Platform.Mac -> action.objectAt("mac")
                    Platform.Windows -> action.objectAt("windows")
                    Platform.Unsupported -> action.objectAt("mac") ?: action.objectAt("windows")
                }
                chosen?.let { describe(it, platform) }
                    ?: ActionSummary("Not available on this computer", if (action.objectAt("mac") != null) "macOS only" else "Windows only")
            }
            "hotkey" -> summary("Shortcut", ShortcutText.format(action.strings("keys"), shortcutPlatform), icon)
            "openUrl" -> {
                val url = action.string("url").orEmpty()
                summary("Open website", shorten(CatalogEntries.hostOf(url).ifEmpty { url }), icon)
            }
            "openApp" -> summary("Open", shorten(baseName(action.string("app").orEmpty())), icon ?: "window")
            "media" -> summary(MEDIA_NAMES[action.string("command")] ?: "Media", action.string("app"), icon)
            "text" -> summary("Type text", shorten(action.string("text").orEmpty().substringBefore('\n')), icon)
            "shell" -> summary("Run command", shorten(action.string("command").orEmpty().substringBefore('\n')), icon)
            "multi" -> {
                val count = (action["actions"] as? JsonArray).orEmpty().count { (it as? JsonObject)?.string("type") != "delay" }
                summary("Multiple steps", "$count step${if (count == 1) "" else "s"}", icon ?: "layers")
            }
            "delay" -> summary("Pause", "${action.number("ms")?.toLong() ?: 0} ms", "timer")
            "meeting" -> summary(MEETING_NAMES[action.string("command")] ?: "Meeting", action.string("app"), icon)
            "snippet" -> summary("Snippet", action.string("snippet"), icon)
            "pasteClip" -> summary("Paste clipboard item", "#${(action.number("index")?.toInt() ?: 0) + 1}", icon)
            "sendClipboard" -> summary("Send clipboard", relayTarget(action), icon)
            "sendFiles" -> summary("Send files", relayTarget(action), icon)
            else -> summary("Action", action.string("type"), icon)
        }
    }

    /** One editor row per step: a pause shows its length, anything else its summary. */
    fun stepViews(steps: List<JsonObject>, platform: Platform): List<StepView> = steps.map { step ->
        if (step.string("type") == "delay") StepView.Delay(step.number("ms")?.toInt() ?: 0) else StepView.Action(describe(step, platform))
    }

    private fun relayTarget(action: JsonObject): String? = action.string("toName") ?: if (action.string("to") == "other") "Other computer" else null

    private fun summary(title: String, detail: String?, icon: String?) = ActionSummary(title, detail?.takeIf { it.isNotEmpty() }, icon)

    internal fun shorten(text: String, max: Int = DETAIL_MAX): String {
        val clean = text.replace(WHITESPACE, " ").trim()
        return if (clean.length <= max) clean else "${clean.take(max - 1).trimEnd()}…"
    }

    private fun baseName(path: String): String = (path.split(PATH_SEPARATORS).lastOrNull { it.isNotEmpty() } ?: path).replace(APP_SUFFIX, "")
}
