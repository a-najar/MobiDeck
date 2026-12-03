package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.ActionValidator
import dev.youdroid.mobideck.desktop.server.actions.HotkeyKeys
import dev.youdroid.mobideck.desktop.server.actions.HotkeySplit
import dev.youdroid.mobideck.desktop.server.actions.HttpUrls
import dev.youdroid.mobideck.desktop.server.actions.MeetingApp
import dev.youdroid.mobideck.desktop.server.actions.MeetingCommand
import dev.youdroid.mobideck.desktop.server.actions.MeetingCommands
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.deriveIcon
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import dev.youdroid.mobideck.desktop.server.editor.cleanText
import dev.youdroid.mobideck.desktop.server.editor.slugify
import java.net.URI
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The catalogue entries. Reference: the ENTRIES table of desktop-companion/src/action-catalog.ts —
// same ids, names, icons, default labels, hints, platforms, and the same actions built from the
// same parameters. PURE: no I/O.

/** One row of the picker and how to build its key. */
internal class CatalogEntry(
    val id: String,
    val category: ActionCategoryId,
    val name: String,
    val icon: String,
    val defaultLabel: String,
    val form: ActionForm,
    /** Platforms the entry works on. */
    val platforms: Set<Platform>,
    /** Platform-specific name ("Task view" on Windows). */
    val names: Map<Platform, String> = emptyMap(),
    val labels: Map<Platform, String> = emptyMap(),
    /** Short explanation shown in the list (the shortcut it sends, …). */
    val hints: Map<Platform, String> = emptyMap(),
    val build: (ActionParams, CatalogContext) -> CatalogBuild,
)

internal object CatalogEntries {
    val MEDIA_PLAYERS = listOf("Music", "Spotify")

    // Windows targets for things SendKeys cannot press (it has no Windows key): shell URIs opened
    // with Start-Process. Both are standard Windows 10/11 URIs.
    private const val WINDOWS_SNIP = "ms-screenclip:"
    private const val WINDOWS_TASK_VIEW = "shell:::{3080F90E-D7AD-11D9-BD98-0000947B0257}"
    private const val WINDOWS_SHOW_DESKTOP = "shell:::{3080F90D-D7AD-11D9-BD98-0000947B0257}"

    // Quoted so PowerShell passes "user32.dll,LockWorkStation" as one argument.
    const val WINDOWS_LOCK = "rundll32.exe 'user32.dll,LockWorkStation'"

    // Display power (macOS). Sleeping the display keeps the Mac awake; with "Require password after
    // screen saver begins or display is turned off" it also locks.
    const val MAC_SLEEP_DISPLAY = "/usr/bin/pmset displaysleepnow"

    // Declares user activity for 2 s: turns the display on (at the login prompt when locked). Never
    // types or enters a password.
    const val MAC_WAKE_DISPLAY = "/usr/bin/caffeinate -u -t 2"

    private val BOTH = setOf(Platform.Mac, Platform.Windows)
    private val MAC_ONLY = setOf(Platform.Mac)

    private val SNIPPET_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val CLIP_NUMBER = Regex("^[1-9][0-9]?$")
    private val SERVER_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
    private val SCHEME = Regex("^[a-z][a-z0-9+.-]*:", RegexOption.IGNORE_CASE)
    private val PATH_SEPARATORS = Regex("[\\\\/]+")
    private val APP_SUFFIX = Regex("\\.app$", RegexOption.IGNORE_CASE)
    private val APP_DIR = Regex("\\.app/?$", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")
    private const val MAX_TARGET_NAME = 64
    private const val MAX_RELAY_LABEL = 24
    private const val MAX_MEETING_LABEL = 24

    // ---------------------------------------------------------------------------------------------
    // Helpers

    private fun fail(message: String): CatalogBuild = CatalogBuild.Refused(message)

    fun labelOr(params: ActionParams, fallback: String): String = params.label?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: fallback

    private fun key(
        kind: String,
        label: String,
        slugFallback: String,
        icon: String?,
        action: JsonObject,
        noImage: Boolean = false,
    ): CatalogBuild = CatalogBuild.Built(NewKey(idBase = "$kind-${slugify(label, slugFallback)}", label = label, icon = icon, action = action, noImage = noImage))

    private fun baseName(path: String): String = path.split(PATH_SEPARATORS).lastOrNull { it.isNotEmpty() } ?: path

    // ---------------------------------------------------------------------------------------------
    // Builders

    private fun fixed(kind: String, icon: String, action: JsonObject, fallbackLabel: String): (ActionParams, CatalogContext) -> CatalogBuild =
        { params, _ -> key(kind, labelOr(params, fallbackLabel), kind, icon, action) }

    private fun media(command: String, icon: String, defaultLabel: String): (ActionParams, CatalogContext) -> CatalogBuild = { params, _ ->
        val player = params.player?.takeIf { it.isNotEmpty() }
        if (player != null && player !in MEDIA_PLAYERS) {
            fail("Choose a player: ${MEDIA_PLAYERS.joinToString(" or ")}.")
        } else {
            // The `app` only matters on macOS; Windows sends a media key to the active player.
            val action = if (player == null) action("media", "command" to command) else action("media", "command" to command, "app" to player)
            key("media", labelOr(params, defaultLabel), "media", icon, action)
        }
    }

    /** The other platform's variant is written too, so a profile copied to another computer works. */
    private fun system(icon: String, defaultLabel: (CatalogContext) -> String, mac: JsonObject?, windows: JsonObject?): (ActionParams, CatalogContext) -> CatalogBuild =
        { params, context ->
            // A Windows openApp of a shell URI has no app picture to extract: keep the named icon.
            val noImage = windows?.string("type") == "openApp"
            key("system", labelOr(params, defaultLabel(context)), "system", icon, variant(mac, windows), noImage)
        }

    private fun system(icon: String, defaultLabel: String, mac: JsonObject?, windows: JsonObject? = null) = system(icon, { defaultLabel }, mac, windows)

    private fun winOpen(target: String): JsonObject = action("openApp", "app" to target)

    private fun toggle(icon: String, defaultLabel: String, vararg config: Pair<String, String>): (ActionParams, CatalogContext) -> CatalogBuild = { params, _ ->
        val label = labelOr(params, defaultLabel)
        val toggle = JsonObject(config.associate { (k, v) -> k to JsonPrimitive(v) })
        CatalogBuild.Built(NewKey(idBase = "toggle-${slugify(label, "toggle")}", label = label, icon = icon, toggle = toggle))
    }

    private fun liveKey(icon: String, defaultLabel: String, action: JsonObject? = null, live: (CatalogContext) -> JsonObject): (ActionParams, CatalogContext) -> CatalogBuild =
        { params, context ->
            val label = labelOr(params, defaultLabel)
            CatalogBuild.Built(NewKey(idBase = "live-${slugify(label, "live")}", label = label, icon = icon, action = action, live = live(context)))
        }

    private fun source(name: String, vararg extra: Pair<String, String>): JsonObject =
        JsonObject(mapOf("source" to JsonPrimitive(name)) + extra.map { (k, v) -> k to JsonPrimitive(v) })

    private fun meeting(command: MeetingCommand, app: MeetingApp?, icon: String, defaultLabel: String): (ActionParams, CatalogContext) -> CatalogBuild = { params, _ ->
        val action = if (app == null) action("meeting", "command" to command.wire) else action("meeting", "command" to command.wire, "app" to app.wire)
        key("meeting", labelOr(params, defaultLabel), "meeting", icon, action)
    }

    private fun buildShortcut(params: ActionParams, context: CatalogContext): CatalogBuild {
        val keys = params.keys
        if (keys.isNullOrEmpty()) return fail("Press the shortcut first.")
        val split = when (val result = HotkeyKeys.split(keys)) {
            is HotkeySplit.Invalid -> return fail("That shortcut can't be used: it ${result.reason}.")
            is HotkeySplit.Ok -> result.hotkey
        }
        HotkeyKeys.unavailableReason(split, context.platform)?.let { return fail("That shortcut can't be sent on this computer: $it.") }
        val normalised = split.modifiers.map { it.wire } + split.key
        val action = hotkey(normalised)
        val label = labelOr(params, ShortcutText.format(normalised, context.platform))
        return CatalogBuild.Built(
            NewKey(
                idBase = "hotkey-${normalised.joinToString("-") { slugify(it, "key") }}",
                label = label,
                icon = deriveIcon(action, context.platform) ?: "keyboard",
                // Recorded on this computer, for this computer (⌘ shortcuts mean nothing on Windows).
                action = onlyOn(context.platform, action),
            ),
        )
    }

    private fun buildText(params: ActionParams, @Suppress("UNUSED_PARAMETER") context: CatalogContext): CatalogBuild {
        val text = params.text?.let(::normaliseNewlines)
        if (text.isNullOrBlank()) return fail("Enter the text to type.")
        if (text.length > ActionValidator.MAX_TEXT_LENGTH) return fail("The text can be at most ${ActionValidator.MAX_TEXT_LENGTH} characters.")
        if (hasControlExceptTabNewline(text)) return fail("The text contains control characters.")
        val firstLine = text.trim().split('\n').first()
        return key("text", labelOr(params, firstLine.ifEmpty { "Text" }), "text", "text", action("text", "text" to text))
    }

    private fun buildUrl(params: ActionParams, @Suppress("UNUSED_PARAMETER") context: CatalogContext): CatalogBuild {
        val raw = params.url?.trim().orEmpty()
        if (raw.isEmpty()) return fail("Enter a web address.")
        if (raw.length > ActionValidator.MAX_URL_LENGTH) return fail("Web addresses can be at most ${ActionValidator.MAX_URL_LENGTH} characters.")
        // "example.com" is what people type: assume https.
        val withScheme = if (SCHEME.containsMatchIn(raw)) raw else "https://$raw"
        val url = HttpUrls.normalise(withScheme) ?: return fail("Enter a web address starting with http:// or https://.")
        return key("url", labelOr(params, hostOf(url)), "link", "globe", action("openUrl", "url" to url))
    }

    private fun buildPath(params: ActionParams, context: CatalogContext): CatalogBuild {
        val requested = params.path?.takeIf { it.isNotEmpty() } ?: return fail("Choose a file or folder first.")
        val picked = context.findPickedPath(requested)
            ?: return fail("Choose the file or folder again (only paths from the Choose… dialog can be used).")
        val path = picked.path
        val label = labelOr(params, baseName(path).replace(APP_SUFFIX, ""))
        val icon = if (picked.isDirectory) "folder" else "file"
        if (context.platform == Platform.Mac) {
            // An application bundle opens as an app, with its own icon.
            if (picked.isDirectory && APP_DIR.containsMatchIn(path)) return key("app", label, "app", null, variant(mac = action("openApp", "app" to path)))
            // `open -a` only opens applications, so documents and folders go through /usr/bin/open,
            // with the dialog's path single-quoted (the one shell string here; it cannot break out).
            return key("open", label, "path", icon, variant(mac = action("shell", "command" to "/usr/bin/open -- ${ShortcutText.shellQuote(path)}")))
        }
        // Windows: Start-Process opens a file with its default app and a folder in Explorer.
        if (path.length > ActionValidator.MAX_APP_LENGTH) return fail("That path is too long (at most ${ActionValidator.MAX_APP_LENGTH} characters on Windows).")
        return key("open", label, "path", icon, variant(windows = action("openApp", "app" to path)), noImage = true)
    }

    private fun buildShell(params: ActionParams, context: CatalogContext): CatalogBuild {
        val command = params.command?.let(::normaliseNewlines).orEmpty()
        if (command.isBlank()) return fail("Enter a command.")
        if (command.length > ActionValidator.MAX_SHELL_LENGTH) return fail("Commands can be at most ${ActionValidator.MAX_SHELL_LENGTH} characters.")
        if (hasControlExceptTabNewline(command)) return fail("The command contains control characters.")
        val firstWord = command.trim().split(WHITESPACE).first()
        return key("shell", labelOr(params, baseName(firstWord)), "command", "terminal", onlyOn(context.platform, action("shell", "command" to command)))
    }

    // v1.4: the snippet id is checked against the profile's library when the edit is validated.
    private fun buildSnippet(params: ActionParams, @Suppress("UNUSED_PARAMETER") context: CatalogContext): CatalogBuild {
        val id = params.snippet?.takeIf { it.isNotEmpty() } ?: return fail("Choose a snippet first (add one under Snippets if the list is empty).")
        if (!SNIPPET_ID.matches(id)) return fail("That snippet is not in the list.")
        return key("snippet", labelOr(params, "Snippet"), "snippet", "snippet", action("snippet", "snippet" to id))
    }

    private fun buildPasteClip(params: ActionParams, @Suppress("UNUSED_PARAMETER") context: CatalogContext): CatalogBuild {
        val raw = params.clip ?: "1"
        val n = raw.takeIf(CLIP_NUMBER::matches)?.toInt()
        if (n == null || n > ActionValidator.MAX_CLIP_INDEX + 1) return fail("Choose a clipboard item from 1 to ${ActionValidator.MAX_CLIP_INDEX + 1}.")
        return key("clip", labelOr(params, "Clip $n"), "clip", "clipboard", action("pasteClip", "index" to n - 1))
    }

    // v1.6: send to another computer through the phone. The target is "other" (the only other
    // computer) or one picked from the CURRENT peers list; its id and name are stored in the action.
    private fun relay(type: String, icon: String, defaultLabel: String): (ActionParams, CatalogContext) -> CatalogBuild = { params, context ->
        val choice = params.peer?.takeIf { it.isNotEmpty() } ?: "other"
        when {
            choice == "other" -> key("send", labelOr(params, defaultLabel), "send", icon, action(type, "to" to "other"))
            !SERVER_ID.matches(choice) -> fail("Choose a computer from the list.")
            else -> {
                val peer = context.peers().firstOrNull { it.id.equals(choice, ignoreCase = true) }
                if (peer == null) {
                    fail("That computer is no longer connected to your phone. Choose another, or “Other computer”.")
                } else {
                    val toName = peer.name.map { if (it.code < 0x20 || it.code == 0x7f) ' ' else it }.joinToString("").trim().take(MAX_TARGET_NAME).ifEmpty { "Computer" }
                    val fallback = "${defaultLabel.substringBefore(' ')} → $toName".take(MAX_RELAY_LABEL)
                    key("send", labelOr(params, fallback), "send", icon, action(type, "to" to peer.id.lowercase(), "toName" to toName))
                }
            }
        }
    }

    fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty().removePrefix("www.")

    // ---------------------------------------------------------------------------------------------
    // The tables

    private val LIVE_ENTRIES: List<CatalogEntry> = listOf(
        live("live-cpu", "CPU load", "cpu", "CPU", BOTH, both("Live % · gauge")) { source("cpu") },
        live("live-memory", "Memory in use", "memory", "RAM", BOTH, both("Live % · gauge")) { source("memory") },
        live("live-battery", "Battery", "battery", "Battery", BOTH, both("Level · charging")) { source("battery") },
        live("live-clock", "Clock", "clock", "Clock", BOTH, both("Time and date")) { source("clock") },
        live(
            "live-now-playing", "Now playing", "music", "Now playing", MAC_ONLY,
            mapOf(Platform.Mac to "Spotify / Music · artwork · tap = play/pause"),
            action = action("media", "command" to "playPause"),
        ) { source("nowPlaying") },
        live(
            "live-unread-mail", "Unread mail", "mail", "Mail", BOTH,
            mapOf(Platform.Mac to "Mail, while it is open", Platform.Windows to "Outlook, while it is open"),
        ) { context -> if (context.platform == Platform.Windows) source("unreadMail", "app" to "Outlook") else source("unreadMail") },
        toggleEntry(
            "toggle-mute", "Mute (on/off)", "volume", "Sound", BOTH,
            mapOf(Platform.Mac to "Lit while muted", Platform.Windows to "Mute key (no state)"),
            "builtin" to "mute", "onLabel" to "Muted", "onIcon" to "mute",
        ),
        toggleEntry(
            "toggle-mic", "Microphone (on/off)", "mic", "Mic", MAC_ONLY, mapOf(Platform.Mac to "Input volume 0 · lit while muted"),
            "builtin" to "micMute", "onLabel" to "Mic off", "onIcon" to "mic-off",
        ),
        toggleEntry(
            "toggle-focus", "Focus / Do Not Disturb", "bell", "Focus", MAC_ONLY, mapOf(Platform.Mac to "Shows Focus (needs Full Disk Access)"),
            "builtin" to "doNotDisturb", "onLabel" to "Focus on", "onIcon" to "bell-off",
        ),
    )

    private data class MeetingLook(val icon: String, val name: String, val label: String, val idPart: String)

    private val MEETING_LOOK = linkedMapOf(
        MeetingCommand.ToggleMute to MeetingLook("mic-off", "mute", "Mute", "mute"),
        MeetingCommand.ToggleVideo to MeetingLook("camera-off", "camera", "Camera", "camera"),
        MeetingCommand.RaiseHand to MeetingLook("hand", "raise hand", "Hand", "hand"),
        MeetingCommand.Leave to MeetingLook("phone-off", "leave", "Leave", "leave"),
    )

    private val MEETING_APP_NAMES = mapOf(MeetingApp.Zoom to "Zoom", MeetingApp.Teams to "Microsoft Teams", MeetingApp.Meet to "Google Meet")

    /** One entry per app and command it has a shortcut for; hints show the shortcut sent. */
    private fun meetingAppEntries(app: MeetingApp): List<CatalogEntry> {
        val shortcuts = MeetingCommands.SHORTCUTS.getValue(app)
        return MEETING_LOOK.mapNotNull { (command, look) ->
            val perPlatform = listOf(Platform.Mac, Platform.Windows).mapNotNull { p -> shortcuts[p]?.get(command)?.let { p to it } }.toMap()
            if (perPlatform.isEmpty()) return@mapNotNull null
            val appName = MEETING_APP_NAMES.getValue(app)
            val short = if (app == MeetingApp.Meet) "Meet" else appName.removePrefix("Microsoft ")
            val label = "$short ${look.label}".take(MAX_MEETING_LABEL)
            CatalogEntry(
                id = "meeting-${app.wire}-${look.idPart}",
                category = ActionCategoryId.Meeting,
                name = "$appName: ${look.name}",
                icon = look.icon,
                defaultLabel = label,
                form = ActionForm.None,
                platforms = perPlatform.keys,
                hints = perPlatform.mapValues { (p, keys) -> ShortcutText.format(keys, p) },
                build = meeting(command, app, look.icon, label),
            )
        }
    }

    private val MEETING_ENTRIES: List<CatalogEntry> = listOf(
        // Whichever of Zoom / Teams is running; the toggles light up where Zoom lets us read its state.
        toggleEntry(
            "meeting-mute", "Mic mute (Zoom or Teams)", "mic", "Mic", BOTH,
            mapOf(Platform.Mac to "Lit while muted (Zoom)", Platform.Windows to "Zoom or Teams"),
            "builtin" to "meetingMute", "onLabel" to "Muted", "onIcon" to "mic-off", category = ActionCategoryId.Meeting,
        ),
        toggleEntry(
            "meeting-camera", "Camera (Zoom or Teams)", "camera", "Camera", BOTH,
            mapOf(Platform.Mac to "Lit while on (Zoom)", Platform.Windows to "Zoom or Teams"),
            "builtin" to "meetingCamera", "onLabel" to "Camera on", category = ActionCategoryId.Meeting,
        ),
        toggleEntry(
            "meeting-hand", "Raise hand (Zoom or Teams)", "hand", "Hand", BOTH,
            mapOf(Platform.Mac to "Lit while raised (Zoom)", Platform.Windows to "Zoom or Teams"),
            "builtin" to "meetingHand", "onLabel" to "Hand up", category = ActionCategoryId.Meeting,
        ),
        CatalogEntry(
            "meeting-leave", ActionCategoryId.Meeting, "Leave meeting (Zoom or Teams)", "phone-off", "Leave", ActionForm.None, BOTH,
            hints = both("Zoom asks to confirm"), build = meeting(MeetingCommand.Leave, null, "phone-off", "Leave"),
        ),
    ) + meetingAppEntries(MeetingApp.Zoom) + meetingAppEntries(MeetingApp.Teams) + meetingAppEntries(MeetingApp.Meet)

    val ENTRIES: List<CatalogEntry> = listOf(
        // Media (the media action works on both; the macOS player can be chosen).
        CatalogEntry("play-pause", ActionCategoryId.Media, "Play/Pause", "play-pause", "Play/Pause", ActionForm.Media, BOTH, build = media("playPause", "play-pause", "Play/Pause")),
        CatalogEntry("next-track", ActionCategoryId.Media, "Next track", "next", "Next", ActionForm.Media, BOTH, build = media("next", "next", "Next")),
        CatalogEntry("previous-track", ActionCategoryId.Media, "Previous track", "previous", "Previous", ActionForm.Media, BOTH, build = media("previous", "previous", "Previous")),
        // Sound
        CatalogEntry("volume-up", ActionCategoryId.Sound, "Volume up", "volume-up", "Vol +", ActionForm.None, BOTH, build = fixed("sound", "volume-up", action("media", "command" to "volumeUp"), "Vol +")),
        CatalogEntry("volume-down", ActionCategoryId.Sound, "Volume down", "volume-down", "Vol -", ActionForm.None, BOTH, build = fixed("sound", "volume-down", action("media", "command" to "volumeDown"), "Vol -")),
        CatalogEntry("mute", ActionCategoryId.Sound, "Mute", "mute", "Mute", ActionForm.None, BOTH, build = fixed("sound", "mute", action("media", "command" to "mute"), "Mute")),
        // System (per-platform variants, like the example profile)
        CatalogEntry(
            "screenshot-area", ActionCategoryId.System, "Screenshot (selection)", "screenshot", "Screenshot", ActionForm.None, BOTH,
            hints = mapOf(Platform.Mac to "⌘⇧4", Platform.Windows to "Snipping (Win+Shift+S)"),
            build = system("screenshot", "Screenshot", hotkey("cmd", "shift", "4"), winOpen(WINDOWS_SNIP)),
        ),
        CatalogEntry(
            "screenshot-full", ActionCategoryId.System, "Screenshot (full screen)", "screenshot", "Full screen", ActionForm.None, MAC_ONLY,
            hints = mapOf(Platform.Mac to "⌘⇧3"), build = system("screenshot", "Full screen", hotkey("cmd", "shift", "3")),
        ),
        CatalogEntry(
            "lock-screen", ActionCategoryId.System, "Lock screen", "lock", "Lock", ActionForm.None, BOTH,
            hints = mapOf(Platform.Mac to "⌃⌘Q", Platform.Windows to "Locks the PC"),
            build = system("lock", "Lock", hotkey("cmd", "ctrl", "q"), action("shell", "command" to WINDOWS_LOCK)),
        ),
        CatalogEntry(
            "sleep-display", ActionCategoryId.System, "Sleep display", "sleep", "Display off", ActionForm.None, MAC_ONLY,
            hints = mapOf(Platform.Mac to "Screen off"), build = system("sleep", "Display off", action("shell", "command" to MAC_SLEEP_DISPLAY)),
        ),
        CatalogEntry(
            "wake-display", ActionCategoryId.System, "Wake display", "brightness-up", "Wake", ActionForm.None, MAC_ONLY,
            hints = mapOf(Platform.Mac to "Screen on"), build = system("brightness-up", "Wake", action("shell", "command" to MAC_WAKE_DISPLAY)),
        ),
        // v1.4: a toggle key, lit while the marked caffeinate runs (live keys read it, phase 3).
        toggleEntry(
            "keep-awake", "Keep awake (on/off)", "coffee", "Keep awake", MAC_ONLY, mapOf(Platform.Mac to "On/off · 12 h max · lit while on"),
            "builtin" to "keepAwake", "onLabel" to "Awake", category = ActionCategoryId.System,
        ),
        CatalogEntry(
            "mission-control", ActionCategoryId.System, "Mission Control", "mission-control", "Mission Ctrl", ActionForm.None, BOTH,
            names = mapOf(Platform.Windows to "Task view"), labels = mapOf(Platform.Windows to "Task view"),
            hints = mapOf(Platform.Mac to "⌃↑", Platform.Windows to "Win+Tab"),
            build = system(
                "mission-control",
                { if (it.platform == Platform.Windows) "Task view" else "Mission Ctrl" },
                hotkey("ctrl", "up"),
                winOpen(WINDOWS_TASK_VIEW),
            ),
        ),
        CatalogEntry(
            "show-desktop", ActionCategoryId.System, "Show desktop", "window", "Desktop", ActionForm.None, BOTH,
            hints = mapOf(Platform.Mac to "F11", Platform.Windows to "Win+D"),
            build = system("window", "Desktop", hotkey("f11"), winOpen(WINDOWS_SHOW_DESKTOP)),
        ),
        CatalogEntry(
            "emoji", ActionCategoryId.System, "Emoji & symbols", "emoji", "Emoji", ActionForm.None, MAC_ONLY,
            hints = mapOf(Platform.Mac to "⌃⌘Space"), build = system("emoji", "Emoji", hotkey("cmd", "ctrl", "space")),
        ),
        CatalogEntry(
            "search", ActionCategoryId.System, "Spotlight", "search", "Spotlight", ActionForm.None, BOTH,
            names = mapOf(Platform.Windows to "Start / Search"), labels = mapOf(Platform.Windows to "Search"),
            hints = mapOf(Platform.Mac to "⌘Space", Platform.Windows to "Ctrl+Esc"),
            build = system("search", { if (it.platform == Platform.Windows) "Search" else "Spotlight" }, hotkey("cmd", "space"), hotkey("ctrl", "escape")),
        ),
        // Custom: forms
        CatalogEntry("shortcut", ActionCategoryId.Custom, "Keyboard shortcut…", "keyboard", "Shortcut", ActionForm.Shortcut, BOTH, build = ::buildShortcut),
        CatalogEntry("type-text", ActionCategoryId.Custom, "Type text…", "text", "Text", ActionForm.Text, BOTH, build = ::buildText),
        CatalogEntry("open-website", ActionCategoryId.Custom, "Open website…", "globe", "Website", ActionForm.Url, BOTH, build = ::buildUrl),
        CatalogEntry("open-path", ActionCategoryId.Custom, "Open file or folder…", "folder", "Open", ActionForm.Path, BOTH, build = ::buildPath),
        // Advanced
        CatalogEntry("shell-command", ActionCategoryId.Advanced, "Run shell command…", "terminal", "Command", ActionForm.Shell, BOTH, build = ::buildShell),
    ) + LIVE_ENTRIES + MEETING_ENTRIES + listOf(
        // v1.4 Clipboard & snippets
        CatalogEntry(
            "snippet", ActionCategoryId.Clipboard, "Snippet…", "snippet", "Snippet", ActionForm.Snippet, BOTH,
            hints = both("Types a saved text"), build = ::buildSnippet,
        ),
        CatalogEntry(
            "paste-clip", ActionCategoryId.Clipboard, "Paste recent clipboard item…", "clipboard", "Clip 1", ActionForm.Clip, BOTH,
            hints = both("Needs clipboard history"), build = ::buildPasteClip,
        ),
        // v1.6 Other computers (through the phone)
        CatalogEntry(
            "send-clipboard", ActionCategoryId.Relay, "Send clipboard to…", "clipboard", "Send clip", ActionForm.Peer, BOTH,
            hints = both("Copy here, paste there"), build = relay("sendClipboard", "clipboard", "Send clip"),
        ),
        CatalogEntry(
            "send-files", ActionCategoryId.Relay, "Send files to…", "share", "Send files", ActionForm.Peer, BOTH,
            hints = both("Opens a file picker here"), build = relay("sendFiles", "share", "Send files"),
        ),
    )

    val BY_ID: Map<String, CatalogEntry> = ENTRIES.associateBy { it.id }

    private fun both(hint: String) = mapOf(Platform.Mac to hint, Platform.Windows to hint)

    private fun live(
        id: String,
        name: String,
        icon: String,
        label: String,
        platforms: Set<Platform>,
        hints: Map<Platform, String>,
        action: JsonObject? = null,
        source: (CatalogContext) -> JsonObject,
    ) = CatalogEntry(id, ActionCategoryId.Live, name, icon, label, ActionForm.None, platforms, hints = hints, build = liveKey(icon, label, action, source))

    private fun toggleEntry(
        id: String,
        name: String,
        icon: String,
        label: String,
        platforms: Set<Platform>,
        hints: Map<Platform, String>,
        vararg config: Pair<String, String>,
        category: ActionCategoryId = ActionCategoryId.Live,
    ) = CatalogEntry(id, category, name, icon, label, ActionForm.None, platforms, hints = hints, build = toggle(icon, label, *config))
}
