package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

// Built-in, per-app Touch strip contents, modelled on what Apple's own apps (and popular third-party
// ones) put on the MacBook Pro Touch Bar. DATA-DRIVEN: one table, matched against the frontmost app,
// used for apps the profile's `touchStrip.apps` doesn't mention. Reference:
// desktop-companion/src/strip/app-defaults.ts. Shortcuts are platform variants: ⌘ on macOS, Ctrl (or
// the Windows convention) on Windows; every hotkey goes through the normal whitelist.

data class AppMatcher(
    /** Display names (case-insensitive), e.g. "Safari". */
    val names: List<String> = emptyList(),
    /** macOS bundle ids (case-insensitive). */
    val bundleIds: List<String> = emptyList(),
    /** macOS bundle id prefixes, e.g. "com.jetbrains." for every JetBrains IDE. */
    val bundlePrefixes: List<String> = emptyList(),
    /** Windows executable names without ".exe" (case-insensitive). */
    val exes: List<String> = emptyList(),
)

data class AppDefault(
    /** Name of the group, for tests and the README. */
    val group: String,
    val match: AppMatcher,
    val items: List<StripItemConfig>,
)

private fun hk(mac: List<String>?, windows: List<String>?): JsonObject = buildJsonObject {
    mac?.let { put("mac", hotkeyAction(*it.toTypedArray())) }
    windows?.let { put("windows", hotkeyAction(*it.toTypedArray())) }
}

private fun button(id: String, label: String, icon: String, action: JsonObject) = StripButtonConfig(id = id, label = label, icon = icon, action = action)

/** [app] picks the macOS player (Music by default); Windows sends the system media key. */
private fun media(command: String, app: String?): JsonObject = buildJsonObject {
    put("mac", mediaAction(command, app))
    put("windows", mediaAction(command))
}

private fun mediaButtons(app: String? = null): List<StripItemConfig> = listOf(
    button("track-previous", "Previous", "previous", media("previous", app)),
    button("track-play", "Play/Pause", "play-pause", media("playPause", app)),
    button("track-next", "Next", "next", media("next", app)),
)

private val EMOJI_ITEM = StripBuiltinRef("emoji")

private val BROWSER_ITEMS = listOf(
    button("back", "Back", "back", hk(listOf("cmd", "["), listOf("alt", "left"))),
    button("forward", "Forward", "forward", hk(listOf("cmd", "]"), listOf("alt", "right"))),
    button("reload", "Reload", "reload", hk(listOf("cmd", "r"), listOf("ctrl", "r"))),
    button("address", "Address", "search", hk(listOf("cmd", "l"), listOf("ctrl", "l"))),
    button("new-tab", "New Tab", "new-tab", hk(listOf("cmd", "t"), listOf("ctrl", "t"))),
    button("tab-left", "Prev Tab", "previous", hk(listOf("ctrl", "shift", "tab"), listOf("ctrl", "shift", "tab"))),
    button("tab-right", "Next Tab", "next", hk(listOf("ctrl", "tab"), listOf("ctrl", "tab"))),
)

private val IDE_FIND = button("find", "Find", "search", hk(listOf("cmd", "f"), listOf("ctrl", "f")))
private val IDE_COMMENT = button("comment", "Comment", "comment", hk(listOf("cmd", "/"), listOf("ctrl", "/")))

val APP_DEFAULTS: List<AppDefault> = listOf(
    AppDefault(
        "browser",
        AppMatcher(
            names = listOf("Safari", "Google Chrome", "Chrome", "Firefox", "Arc", "Microsoft Edge", "Brave Browser"),
            bundleIds = listOf(
                "com.apple.Safari", "com.apple.SafariTechnologyPreview", "com.google.Chrome", "org.mozilla.firefox",
                "company.thebrowser.Browser", "com.microsoft.edgemac", "com.brave.Browser",
            ),
            exes = listOf("chrome", "firefox", "msedge", "brave", "arc"),
        ),
        BROWSER_ITEMS,
    ),
    AppDefault(
        "finder",
        AppMatcher(names = listOf("Finder"), bundleIds = listOf("com.apple.finder")),
        listOf(
            button("back", "Back", "back", hk(listOf("cmd", "["), null)),
            button("forward", "Forward", "forward", hk(listOf("cmd", "]"), null)),
            button("quick-look", "Quick Look", "search", hk(listOf("space"), null)),
            button("new-folder", "New Folder", "folder", hk(listOf("cmd", "shift", "n"), null)),
        ),
    ),
    AppDefault(
        "explorer",
        AppMatcher(exes = listOf("explorer")),
        listOf(
            button("back", "Back", "back", hk(null, listOf("alt", "left"))),
            button("forward", "Forward", "forward", hk(null, listOf("alt", "right"))),
            button("up", "Up", "folder", hk(null, listOf("alt", "up"))),
            button("new-folder", "New Folder", "folder", hk(null, listOf("ctrl", "shift", "n"))),
        ),
    ),
    AppDefault(
        "terminal",
        AppMatcher(names = listOf("Terminal"), bundleIds = listOf("com.apple.Terminal"), exes = listOf("windowsterminal")),
        listOf(
            button("new-tab", "New Tab", "new-tab", hk(listOf("cmd", "t"), listOf("ctrl", "shift", "t"))),
            button("clear", "Clear", "clear", hk(listOf("cmd", "k"), listOf("ctrl", "l"))),
            button("split", "Split", "split", hk(listOf("cmd", "d"), listOf("alt", "shift", "d"))),
        ),
    ),
    AppDefault(
        "iterm",
        AppMatcher(names = listOf("iTerm2", "iTerm"), bundleIds = listOf("com.googlecode.iterm2")),
        listOf(
            button("new-tab", "New Tab", "new-tab", hk(listOf("cmd", "t"), null)),
            button("clear", "Clear", "clear", hk(listOf("cmd", "k"), null)),
            button("split", "Split", "split", hk(listOf("cmd", "d"), null)),
        ),
    ),
    AppDefault(
        "vscode",
        AppMatcher(
            names = listOf("Code", "Visual Studio Code", "Cursor", "VSCodium"),
            bundleIds = listOf("com.microsoft.VSCode", "com.microsoft.VSCodeInsiders", "com.todesktop.230313mzl4w4u92", "com.vscodium"),
            exes = listOf("code", "cursor", "vscodium"),
        ),
        listOf(
            button("run", "Run", "run", hk(listOf("ctrl", "f5"), listOf("ctrl", "f5"))),
            button("debug", "Debug", "debug", hk(listOf("f5"), listOf("f5"))),
            IDE_FIND,
            IDE_COMMENT,
            button("go-to-file", "Go to File", "file", hk(listOf("cmd", "p"), listOf("ctrl", "p"))),
        ),
    ),
    AppDefault(
        "jetbrains",
        AppMatcher(
            names = listOf(
                "Android Studio", "IntelliJ IDEA", "WebStorm", "PyCharm", "GoLand", "CLion", "Rider", "PhpStorm", "RubyMine",
                "RustRover", "DataGrip", "Fleet",
            ),
            bundleIds = listOf("com.google.android.studio", "com.google.android.studio-EAP"),
            bundlePrefixes = listOf("com.jetbrains."),
            exes = listOf(
                "studio64", "idea64", "webstorm64", "pycharm64", "goland64", "clion64", "rider64", "phpstorm64", "rubymine64",
                "rustrover64", "datagrip64",
            ),
        ),
        listOf(
            button("run", "Run", "run", hk(listOf("ctrl", "r"), listOf("shift", "f10"))),
            button("debug", "Debug", "debug", hk(listOf("ctrl", "d"), listOf("shift", "f9"))),
            IDE_FIND,
            IDE_COMMENT,
            button("go-to-file", "Go to File", "file", hk(listOf("cmd", "shift", "o"), listOf("ctrl", "shift", "n"))),
        ),
    ),
    AppDefault(
        "messaging",
        AppMatcher(
            names = listOf("Messages", "Slack", "Discord", "WhatsApp", "Telegram"),
            bundleIds = listOf("com.apple.MobileSMS", "com.tinyspeck.slackmacgap", "com.hnc.Discord", "net.whatsapp.WhatsApp", "ru.keepcoder.Telegram"),
            exes = listOf("slack", "discord", "whatsapp", "telegram"),
        ),
        listOf(EMOJI_ITEM),
    ),
    AppDefault("music", AppMatcher(names = listOf("Music", "iTunes"), bundleIds = listOf("com.apple.Music", "com.apple.iTunes")), mediaButtons("Music")),
    AppDefault("spotify", AppMatcher(names = listOf("Spotify"), bundleIds = listOf("com.spotify.client"), exes = listOf("spotify")), mediaButtons("Spotify")),
    AppDefault(
        "notes",
        AppMatcher(names = listOf("Notes"), bundleIds = listOf("com.apple.Notes")),
        listOf(
            button("bold", "Bold", "bold", hk(listOf("cmd", "b"), null)),
            button("italic", "Italic", "italic", hk(listOf("cmd", "i"), null)),
            button("underline", "Underline", "underline", hk(listOf("cmd", "u"), null)),
            button("checklist", "Checklist", "checklist", hk(listOf("cmd", "shift", "l"), null)),
            EMOJI_ITEM,
        ),
    ),
    AppDefault(
        "textedit",
        AppMatcher(names = listOf("TextEdit"), bundleIds = listOf("com.apple.TextEdit")),
        listOf(
            button("bold", "Bold", "bold", hk(listOf("cmd", "b"), null)),
            button("italic", "Italic", "italic", hk(listOf("cmd", "i"), null)),
            button("underline", "Underline", "underline", hk(listOf("cmd", "u"), null)),
            EMOJI_ITEM,
        ),
    ),
)

/** Unknown apps (and no app at all): media buttons, like the Touch Bar's default strip. */
val FALLBACK_ITEMS: List<StripItemConfig> = mediaButtons()

private val EXE_SUFFIX = Regex("\\.exe$", RegexOption.IGNORE_CASE)

/** `C:\Program Files\Google\Chrome\chrome.exe` → `chrome`; null for anything that is not an .exe. */
fun exeName(path: String?): String? {
    if (path.isNullOrEmpty()) return null
    val base = path.split('/', '\\').last()
    return if (EXE_SUFFIX.containsMatchIn(base)) base.dropLast(4) else null
}

private fun String.lower() = lowercase(Locale.ROOT)

private fun eq(a: String?, b: String): Boolean = a != null && a.lower() == b.lower()

/** Whether a user-written `apps` key ("Safari", "com.apple.Safari", "chrome", "chrome.exe") names [app]. */
fun appKeyMatches(app: FrontmostAppInfo, key: String): Boolean {
    val k = key.trim()
    val exe = app.exe ?: exeName(app.path)
    return eq(app.name, k) || eq(app.bundleId, k) || eq(exe, k) || eq(exe?.let { "$it.exe" }, k)
}

fun matcherMatches(app: FrontmostAppInfo, matcher: AppMatcher): Boolean {
    val exe = app.exe ?: exeName(app.path)
    if (matcher.bundleIds.any { eq(app.bundleId, it) }) return true
    val bundle = app.bundleId
    if (bundle != null && matcher.bundlePrefixes.any { bundle.lower().startsWith(it.lower()) }) return true
    if (matcher.exes.any { eq(exe, it) }) return true
    return matcher.names.any { eq(app.name, it) }
}

fun builtInDefaultFor(app: FrontmostAppInfo): AppDefault? = APP_DEFAULTS.firstOrNull { matcherMatches(app, it.match) }
