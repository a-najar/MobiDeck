package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.isIconName
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assume

/** Port of desktop-companion/src/action-catalog.test.ts and action-catalog-live.test.ts. */
class ReferenceActionCatalogTest {
    private val catalog = ReferenceActionCatalog()
    private val platforms = listOf(Platform.Mac, Platform.Windows)

    private class Context(override val platform: Platform, private val picked: List<PickedPath> = emptyList(), private val peerList: List<Peer> = emptyList()) : CatalogContext {
        override fun findPickedPath(path: String): PickedPath? = picked.firstOrNull { it.path == path }

        override fun peers(): List<Peer> = peerList
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun built(entryId: String, params: ActionParams = ActionParams(), context: CatalogContext = Context(Platform.Mac)): NewKey =
        when (val result = catalog.build(entryId, params, context)) {
            is CatalogBuild.Built -> result.key
            is CatalogBuild.Refused -> fail("$entryId: ${result.message}")
        }

    private fun refused(entryId: String, params: ActionParams = ActionParams(), context: CatalogContext = Context(Platform.Mac)): String =
        assertIs<CatalogBuild.Refused>(catalog.build(entryId, params, context), entryId).message

    /** Sample parameters that make each form valid on the given platform. */
    private fun sample(entryId: String, platform: Platform): Pair<ActionParams, List<PickedPath>> = when (entryId) {
        "shortcut" -> ActionParams(keys = if (platform == Platform.Mac) listOf("cmd", "shift", "k") else listOf("ctrl", "shift", "k")) to emptyList()
        "type-text" -> ActionParams(text = "Hello\nworld") to emptyList()
        "open-website" -> ActionParams(url = "https://example.com/a b") to emptyList()
        "open-path" -> {
            val path = if (platform == Platform.Mac) "/Users/me/Docs/it's here.pdf" else "C:\\Users\\me\\Docs\\report.pdf"
            ActionParams(path = path) to listOf(PickedPath(path, isDirectory = false))
        }
        "shell-command" -> ActionParams(command = "echo hi") to emptyList()
        "snippet" -> ActionParams(snippet = "sig") to emptyList()
        else -> ActionParams() to emptyList()
    }

    /** Wraps a built key in a one-key profile and runs the normal config validator on it. */
    private fun assertValidates(key: NewKey) {
        val fields = buildMap<String, JsonElement> {
            put("id", JsonPrimitive("k"))
            put("slot", JsonPrimitive(0))
            put("label", JsonPrimitive(key.label))
            key.action?.let { put("action", it) }
            key.toggle?.let { put("toggle", it) }
            key.live?.let { put("live", it) }
            key.icon?.let { put("icon", JsonPrimitive(it)) }
            if (key.noImage) put("image", JsonNull)
        }
        val profile = json("""{"name":"T","columns":1,"rows":1,"pages":[{"id":"p","name":"P","keys":[]}],"snippets":[{"id":"sig","name":"Sig","text":"hi"}]}""")
        val page = JsonObject(mapOf("id" to JsonPrimitive("p"), "name" to JsonPrimitive("P"), "keys" to kotlinx.serialization.json.JsonArray(listOf(JsonObject(fields)))))
        val withKey = JsonObject(profile + ("pages" to kotlinx.serialization.json.JsonArray(listOf(page))))
        val result = validateProfileConfig(withKey, ReferenceActionValidator)
        assertIs<ConfigResult.Ok>(result, result.toString())
    }

    @Test
    fun `every entry builds a valid, runnable action on each platform it lists, and is refused elsewhere`() {
        assertTrue(catalog.entryIds.size >= 17)
        for (id in catalog.entryIds) {
            val listed = assertNotNull(catalog.entryPlatforms(id))
            assertTrue(listed.isNotEmpty(), id)
            for (platform in platforms) {
                val (params, picked) = sample(id, platform)
                val context = Context(platform, picked)
                if (platform !in listed) {
                    assertTrue(refused(id, params, context).contains("not available on"), "$id on $platform should be platform-limited")
                    continue
                }
                val key = built(id, params, context)
                assertTrue(Regex("^[a-z]+-[a-z0-9-]+$").matches(key.idBase), "$id: ${key.idBase}")
                assertTrue(key.label.isNotEmpty(), id)
                key.icon?.let { assertTrue(isIconName(it), "$id: $it") }
                assertValidates(key)
                // v1.4: toggle and live keys are defined by `toggle` / `live`; everything else runs an action.
                assertTrue(key.action != null || key.toggle != null || key.live != null, "$id: a catalogue key always does something")
                val action = key.action ?: continue
                val type = (action["type"] as? JsonPrimitive)?.content
                // v1.6: sendClipboard / sendFiles run in the relay service, never as processes.
                if (type == "sendClipboard" || type == "sendFiles") continue
                // snippet / pasteClip become a `text` action at press time (ActionPreparer).
                val runnable = if (type == "snippet" || type == "pasteClip") json("""{"type":"text","text":"prepared"}""") else action
                assertIs<BuildResult.Ok>(ReferenceCommandBuilder().build(runnable, platform), "$id on $platform")
            }
        }
    }

    @Test
    fun `platform-limited entries are exactly the ones Windows cannot send`() {
        val macOnly = catalog.entryIds.filter { catalog.entryPlatforms(it) == setOf(Platform.Mac) }.sorted()
        assertEquals(listOf("emoji", "keep-awake", "live-now-playing", "screenshot-full", "sleep-display", "toggle-focus", "toggle-mic", "wake-display"), macOnly)
    }

    @Test
    fun `system entries write both platform variants (portable profile), like the example profile`() {
        val key = built("screenshot-area")
        assertEquals(json("""{"mac":{"type":"hotkey","keys":["cmd","shift","4"]},"windows":{"type":"openApp","app":"ms-screenclip:"}}"""), key.action)
        assertEquals("screenshot", key.icon)
        assertTrue(key.noImage, "no app picture for a Windows shell URI")
        assertEquals("system-screenshot", key.idBase)
        val lock = built("lock-screen", context = Context(Platform.Windows))
        val windows = assertNotNull(lock.action?.get("windows") as? JsonObject)
        assertEquals("shell", (windows["type"] as JsonPrimitive).content)
        val commands = assertIs<BuildResult.Ok>(ReferenceCommandBuilder().build(lock.action!!, Platform.Windows)).commands
        // Phase 7: PowerShell runs the shell command as -EncodedCommand; the decoded script is the reference's.
        assertEquals("rundll32.exe 'user32.dll,LockWorkStation'", dev.youdroid.mobideck.desktop.server.windows.PowerShell.scriptOf(commands[0]))
    }

    @Test
    fun `display entries are mac-only shell actions with fixed commands`() {
        mapOf("sleep-display" to CatalogEntries.MAC_SLEEP_DISPLAY, "wake-display" to CatalogEntries.MAC_WAKE_DISPLAY).forEach { (id, command) ->
            assertEquals(json("""{"mac":{"type":"shell","command":"$command"}}"""), built(id).action)
            assertFalse(Platform.Windows in catalog.entryPlatforms(id)!!)
            refused(id, context = Context(Platform.Windows))
        }
        assertFalse(Regex("password|keystroke", RegexOption.IGNORE_CASE).containsMatchIn(CatalogEntries.MAC_WAKE_DISPLAY), "wake never types anything")
    }

    @Test
    fun `media entries - default player omitted, Spotify kept, anything else refused`() {
        assertEquals(NewKey("media-play-pause", "Play/Pause", "play-pause", json("""{"type":"media","command":"playPause"}""")), built("play-pause"))
        assertEquals(
            NewKey("media-skip", "Skip", "next", json("""{"type":"media","command":"next","app":"Spotify"}""")),
            built("next-track", ActionParams(player = "Spotify", label = "  Skip  ")),
        )
        refused("next-track", ActionParams(player = "Terminal"))
    }

    @Test
    fun `shortcut - validated key names, per-platform, icon derived, id from the keys`() {
        val copy = built("shortcut", ActionParams(keys = listOf("cmd", "c")))
        assertEquals(json("""{"mac":{"type":"hotkey","keys":["cmd","c"]}}"""), copy.action)
        assertEquals("copy", copy.icon)
        assertEquals("⌘C", copy.label)
        assertEquals("hotkey-cmd-c", copy.idBase)
        val shot = built("shortcut", ActionParams(keys = listOf("shift", "cmd", "4")))
        assertEquals("screenshot", shot.icon)
        assertEquals("⇧⌘4", shot.label)
        val plain = built("shortcut", ActionParams(keys = listOf("f5")), Context(Platform.Windows))
        assertEquals("F5", plain.label)
        assertEquals("keyboard", plain.icon)
        for (keys in listOf(listOf("cmd"), listOf("ctrl", "nope"), listOf("ctrl", "a", "b"), listOf("ctrl", "ctrl", "a"))) {
            refused("shortcut", ActionParams(keys = keys))
        }
        assertEquals("Press the shortcut first.", refused("shortcut", ActionParams()))
        assertTrue(refused("shortcut", ActionParams(keys = listOf("win", "d")), Context(Platform.Windows)).contains("Windows/Command key"))
        refused("shortcut", ActionParams(keys = listOf("f20")), Context(Platform.Windows))
        refused("shortcut", ActionParams(keys = listOf("f22")))
        // Key names arrive lower-cased, as parseActionParams does.
        assertEquals("hotkey-cmd-c", built("shortcut", ActionParams(keys = listOf("CMD", "C"))).idBase)
    }

    @Test
    fun `website - http(s) only, scheme added for bare hosts, label from the host`() {
        assertEquals(
            NewKey("url-github-com", "github.com", "globe", json("""{"type":"openUrl","url":"https://www.github.com/anthropics"}""")),
            built("open-website", ActionParams(url = "www.github.com/anthropics")),
        )
        for (url in listOf("", "javascript:alert(1)", "file:///etc/passwd", "ftp://x.example", "http://", "https://x.example/${"a".repeat(2100)}")) {
            assertIs<CatalogBuild.Refused>(catalog.build("open-website", ActionParams(url = url), Context(Platform.Mac)), url.take(30))
        }
    }

    @Test
    fun `text - multi-line kept (CRLF normalised), length and control characters checked`() {
        assertEquals(
            NewKey("text-thanks", "Thanks!", "text", json("""{"type":"text","text":"Thanks!\nSee you"}""")),
            built("type-text", ActionParams(text = "Thanks!\r\nSee you"), Context(Platform.Windows)),
        )
        refused("type-text", ActionParams(text = "   "))
        refused("type-text", ActionParams(text = "x".repeat(2001)))
        refused("type-text", ActionParams(text = "a\u0007b"))
    }

    @Test
    fun `open file or folder - only dialog paths, quoted for usr-bin-open on macOS, Start-Process on Windows`() {
        val evil = "/Users/me/x'; rm -rf ~; echo '.txt"
        val mac = built("open-path", ActionParams(path = evil), Context(Platform.Mac, listOf(PickedPath(evil, false))))
        val expected = "/usr/bin/open -- '/Users/me/x'\\''; rm -rf ~; echo '\\''.txt'"
        assertEquals(JsonObject(mapOf("mac" to JsonObject(mapOf("type" to JsonPrimitive("shell"), "command" to JsonPrimitive(expected))))), mac.action)
        assertEquals("file", mac.icon)
        val folder = built("open-path", ActionParams(path = "/Users/me/Projects"), Context(Platform.Mac, listOf(PickedPath("/Users/me/Projects", true))))
        assertEquals(Triple("folder", "Projects", "open-projects"), Triple(folder.icon, folder.label, folder.idBase))
        val app = built("open-path", ActionParams(path = "/Applications/Foo Bar.app"), Context(Platform.Mac, listOf(PickedPath("/Applications/Foo Bar.app", true))))
        assertNull(app.icon)
        assertEquals("Foo Bar", app.label)
        assertEquals(json("""{"mac":{"type":"openApp","app":"/Applications/Foo Bar.app"}}"""), app.action)
        val win = built("open-path", ActionParams(path = "C:\\Users\\me\\Music"), Context(Platform.Windows, listOf(PickedPath("C:\\Users\\me\\Music", true))))
        assertEquals(JsonObject(mapOf("windows" to json("""{"type":"openApp","app":"C:\\Users\\me\\Music"}"""))), win.action)
        assertTrue(win.noImage)
        assertEquals("Music", win.label)
        assertTrue(refused("open-path", ActionParams(path = "/etc/passwd")).contains("Choose… dialog"))
        refused("open-path")
    }

    @Test
    fun `shellQuote survives a round trip through sh (printf only)`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        assertEquals("'a'\\''b'", ShortcutText.shellQuote("a'b"))
        for (value in listOf("it's", "\$(echo pwned) `id` \"z\" \\ ; | & > <", "''", " spaced  out ", "ünïcødé 🎛")) {
            val process = ProcessBuilder("/bin/sh", "-c", "printf %s ${ShortcutText.shellQuote(value)}").start()
            val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
            process.waitFor()
            assertEquals(value, out)
        }
    }

    @Test
    fun `shell - this platform only, terminal icon, label from the program name`() {
        assertEquals(
            NewKey("shell-obs-cli", "obs-cli", "terminal", json("""{"mac":{"type":"shell","command":"/usr/local/bin/obs-cli scene switch"}}""")),
            built("shell-command", ActionParams(command = "/usr/local/bin/obs-cli scene switch")),
        )
        refused("shell-command", ActionParams(command = "  "))
    }

    @Test
    fun `snippet, paste clip and send entries`() {
        assertEquals(json("""{"type":"snippet","snippet":"sig"}"""), built("snippet", ActionParams(snippet = "sig")).action)
        refused("snippet")
        refused("snippet", ActionParams(snippet = "bad id"))
        val clip = built("paste-clip", ActionParams(clip = "3"))
        assertEquals(Pair("Clip 3", json("""{"type":"pasteClip","index":2}""")), clip.label to clip.action)
        assertEquals("Clip 1", built("paste-clip").label)
        refused("paste-clip", ActionParams(clip = "21"))
        refused("paste-clip", ActionParams(clip = "0"))
        assertEquals(json("""{"type":"sendClipboard","to":"other"}"""), built("send-clipboard").action)
        val peerId = "0F8FAD5B-D9CB-469F-A165-70867728950E"
        val sent = built("send-files", ActionParams(peer = peerId), Context(Platform.Mac, peerList = listOf(Peer(peerId, "Work\u0007PC"))))
        assertEquals(json("""{"type":"sendFiles","to":"${peerId.lowercase()}","toName":"Work PC"}"""), sent.action)
        assertEquals("Send → Work PC", sent.label)
        assertTrue(refused("send-files", ActionParams(peer = peerId)).contains("no longer connected"))
        refused("send-files", ActionParams(peer = "laptop"))
    }

    @Test
    fun `refuses unknown entry ids and malformed parameters`() {
        assertTrue(refused("rm-rf").contains("not in the list"))
        refused("constructor")
        refused("mute", ActionParams(label = "a\nb"))
        refused("open-website", ActionParams(url = "https://x.example/\u0000"))
        refused("shortcut", ActionParams(keys = listOf("a", "b", "c", "d", "e", "f", "g")))
        refused("type-text", ActionParams(text = "x".repeat(2001)))
        refused("open-path", ActionParams(path = "p".repeat(1025)))
        refused("play-pause", ActionParams(player = "x".repeat(33)))
    }

    @Test
    fun `formatShortcut`() {
        assertEquals("⇧⌘4", ShortcutText.format(listOf("cmd", "shift", "4"), Platform.Mac))
        assertEquals("Ctrl+Alt+Delete", ShortcutText.format(listOf("ctrl", "alt", "delete"), Platform.Windows))
        assertEquals("⌃↑", ShortcutText.format(listOf("ctrl", "up"), Platform.Mac))
    }

    @Test
    fun `the window view has names, icons and availability but no actions`() {
        val mac = catalog.view(Platform.Mac)
        val all = mac.categories.flatMap { it.entries }
        assertEquals(catalog.entryIds.sorted(), all.map { it.id }.sorted())
        assertEquals(
            listOf("Media", "Sound", "System", "Custom", "Advanced", "Live & toggles", "Meetings", "Clipboard & snippets", "Other computers"),
            mac.categories.map { it.name },
        )
        assertTrue(all.all { isIconName(it.icon) && it.available })
        val windows = catalog.view(Platform.Windows).categories.flatMap { it.entries }
        assertEquals(false, windows.first { it.id == "emoji" }.available)
        assertEquals("Task view", windows.first { it.id == "mission-control" }.name)
        assertEquals("Task view", windows.first { it.id == "mission-control" }.defaultLabel)
        assertTrue(catalog.view(Platform.Unsupported).categories.flatMap { it.entries }.none { it.available })
        assertEquals(listOf("Music", "Spotify"), mac.players)
        assertEquals(24, mac.limits.label)
        assertEquals(20, mac.multiStep.maxSteps)
    }

    // ---- action-catalog-live.test.ts ----

    @Test
    fun `keep awake is a toggle key whose state the desktop reads`() {
        assertEquals(NewKey("toggle-keep-awake", "Keep awake", "coffee", toggle = json("""{"builtin":"keepAwake","onLabel":"Awake"}""")), built("keep-awake"))
    }

    @Test
    fun `live entries build live keys (now playing also plays-pauses, Windows mail asks Outlook)`() {
        val cpu = built("live-cpu", context = Context(Platform.Windows))
        assertEquals(json("""{"source":"cpu"}"""), cpu.live)
        assertNull(cpu.action)
        assertEquals("live-cpu", cpu.idBase)
        assertEquals(
            NewKey("live-song", "Song", "music", action = json("""{"type":"media","command":"playPause"}"""), live = json("""{"source":"nowPlaying"}""")),
            built("live-now-playing", ActionParams(label = "Song")),
        )
        assertEquals(json("""{"source":"unreadMail","app":"Outlook"}"""), built("live-unread-mail", context = Context(Platform.Windows)).live)
        assertEquals(json("""{"source":"unreadMail"}"""), built("live-unread-mail").live)
        listOf("live-memory", "live-battery", "live-clock").forEach { built(it) }
    }

    @Test
    fun `toggle entries carry the on look`() {
        assertEquals(json("""{"builtin":"mute","onLabel":"Muted","onIcon":"mute"}"""), built("toggle-mute").toggle)
        refused("toggle-mic", context = Context(Platform.Windows))
    }

    @Test
    fun `meeting entries cover Zoom, Teams and Meet with their documented shortcuts as hints`() {
        val view = catalog.view(Platform.Mac).categories.first { it.id == ActionCategoryId.Meeting }
        val ids = view.entries.map { it.id }
        for (id in listOf(
            "meeting-mute", "meeting-camera", "meeting-hand", "meeting-leave",
            "meeting-zoom-mute", "meeting-zoom-camera", "meeting-zoom-hand", "meeting-zoom-leave",
            "meeting-teams-mute", "meeting-teams-camera", "meeting-teams-hand", "meeting-teams-leave",
            "meeting-meet-mute", "meeting-meet-camera", "meeting-meet-hand",
        )) {
            assertTrue(id in ids, id)
        }
        assertFalse("meeting-meet-leave" in ids, "Meet has no leave shortcut")
        assertEquals("⇧⌘A", view.entries.first { it.id == "meeting-zoom-mute" }.hint)
        val windows = catalog.view(Platform.Windows).categories.first { it.id == ActionCategoryId.Meeting }
        assertEquals("Ctrl+Shift+O", windows.entries.first { it.id == "meeting-teams-camera" }.hint)
        assertEquals(NewKey("meeting-zoom-hand", "Zoom Hand", "hand", json("""{"type":"meeting","command":"raiseHand","app":"zoom"}""")), built("meeting-zoom-hand"))
        assertEquals("meetingMute", (built("meeting-mute", context = Context(Platform.Windows)).toggle?.get("builtin") as JsonPrimitive).content)
    }
}
