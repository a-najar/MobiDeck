package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.deck.isIconName
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Port of desktop-companion/src/strip/app-defaults.test.ts. */
class AppDefaultsTest {
    private fun group(app: FrontmostAppInfo) = builtInDefaultFor(app)?.group

    /** Table items back in profile.json syntax, to run them through the user validator. */
    private fun asConfig(items: List<StripItemConfig>): JsonElement = JsonArray(
        items.map { item ->
            when (item) {
                is StripBuiltinRef -> JsonPrimitive(item.id)
                is StripButtonConfig -> buildJsonObject {
                    put("id", item.id)
                    put("label", item.label)
                    item.icon?.let { put("icon", it) }
                    put("action", item.action)
                }
                is StripScrubberConfig -> buildJsonObject {
                    put("id", item.id)
                    put("kind", "scrubber")
                    put("label", item.label)
                    item.icon?.let { put("icon", it) }
                    put("items", JsonArray(item.items.map { e -> buildJsonObject { put("label", e.label); e.glyph?.let { put("glyph", it) }; put("action", e.action) } }))
                }
            }
        },
    )

    @Test
    fun `every entry is a valid strip item list, calm (icons, no glyphs, no colours)`() {
        for (entry in APP_DEFAULTS + AppDefault("fallback", AppMatcher(), FALLBACK_ITEMS)) {
            val errors = mutableListOf<ValidationError>()
            val config = validateStripConfig(JsonObject(mapOf("items" to asConfig(entry.items))), entry.group, errors, ReferenceActionValidator)
            assertEquals(emptyList(), errors, entry.group)
            assertNotNull(config)
            assertTrue(entry.items.isNotEmpty() && entry.items.size <= StripLimits.MAX_ITEMS, entry.group)
            for (item in entry.items) {
                when (item) {
                    is StripBuiltinRef -> Unit
                    is StripButtonConfig -> {
                        assertTrue(item.icon != null && isIconName(item.icon!!), "${entry.group}/${item.id} has an icon")
                        assertNull(item.glyph, "${entry.group}/${item.id} has no glyph")
                        assertNull(item.background, "${entry.group}/${item.id} has no colour")
                    }
                    is StripScrubberConfig -> assertTrue(item.icon != null && isIconName(item.icon!!), "${entry.group}/${item.id} has an icon")
                }
            }
        }
    }

    @Test
    fun `every action can actually be built on the platforms it names`() {
        val builder = ReferenceCommandBuilder()
        for (entry in APP_DEFAULTS) {
            for (item in entry.items.filterIsInstance<StripButtonConfig>()) {
                val action = item.action
                val sides = if (action["type"] == null) {
                    listOf(Platform.Mac to "mac", Platform.Windows to "windows").filter { action[it.second] != null }.map { it.first }
                } else {
                    listOf(Platform.Mac, Platform.Windows)
                }
                assertTrue(sides.isNotEmpty(), "${entry.group}/${item.id}")
                for (platform in sides) {
                    val built = builder.build(action, platform)
                    assertIs<BuildResult.Ok>(built, "${entry.group}/${item.id} on $platform: $built")
                }
            }
        }
    }

    @Test
    fun `matches browsers by name, bundle id and Windows exe`() {
        assertEquals("browser", group(FrontmostAppInfo("Safari")))
        assertEquals("browser", group(FrontmostAppInfo("Something", "com.google.Chrome")))
        assertEquals("browser", group(FrontmostAppInfo("Google Chrome", exe = "chrome", path = "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe")))
        assertEquals("browser", group(FrontmostAppInfo("Arc", "company.thebrowser.Browser")))
        assertEquals("browser", group(FrontmostAppInfo("Microsoft Edge", path = "C:\\x\\msedge.exe")))
        assertEquals(
            listOf("back", "forward", "reload", "address", "new-tab", "tab-left", "tab-right"),
            builtInDefaultFor(FrontmostAppInfo("Firefox"))?.items?.map { it.id },
        )
    }

    @Test
    fun `matches Finder, terminals, IDEs (every JetBrains bundle), chat, music and notes`() {
        val cases = listOf(
            FrontmostAppInfo("Finder", "com.apple.finder") to "finder",
            FrontmostAppInfo("File Explorer", exe = "explorer") to "explorer",
            FrontmostAppInfo("Terminal", "com.apple.Terminal") to "terminal",
            FrontmostAppInfo("iTerm2", "com.googlecode.iterm2") to "iterm",
            FrontmostAppInfo("Code", "com.microsoft.VSCode") to "vscode",
            FrontmostAppInfo("Android Studio", "com.google.android.studio") to "jetbrains",
            FrontmostAppInfo("WebStorm", "com.jetbrains.WebStorm") to "jetbrains",
            FrontmostAppInfo("Something New", "com.jetbrains.something") to "jetbrains",
            FrontmostAppInfo("Studio", exe = "studio64") to "jetbrains",
            FrontmostAppInfo("Messages", "com.apple.MobileSMS") to "messaging",
            FrontmostAppInfo("Slack") to "messaging",
            FrontmostAppInfo("Music", "com.apple.Music") to "music",
            FrontmostAppInfo("Spotify", exe = "Spotify") to "spotify",
            FrontmostAppInfo("Notes", "com.apple.Notes") to "notes",
            FrontmostAppInfo("TextEdit") to "textedit",
        )
        for ((app, expected) in cases) assertEquals(expected, group(app), app.toString())
        assertNull(group(FrontmostAppInfo("Calculator", "com.apple.calculator")))
    }

    @Test
    fun `Spotify media buttons target Spotify on macOS`() {
        val play = builtInDefaultFor(FrontmostAppInfo("Spotify"))?.items?.first { it.id == "track-play" } as StripButtonConfig
        assertEquals(
            Json.parseToJsonElement("""{"mac":{"type":"media","command":"playPause","app":"Spotify"},"windows":{"type":"media","command":"playPause"}}"""),
            play.action,
        )
    }

    @Test
    fun `the fallback (unknown apps) is media buttons, not the emoji scrubber`() {
        assertEquals(listOf("track-previous", "track-play", "track-next"), FALLBACK_ITEMS.map { it.id })
    }

    @Test
    fun `profile apps keys match by name, bundle id or exe (with or without exe), case-insensitively`() {
        val safari = FrontmostAppInfo("Safari", "com.apple.Safari", "/Applications/Safari.app")
        assertTrue(appKeyMatches(safari, "safari"))
        assertTrue(appKeyMatches(safari, "com.apple.safari"))
        assertTrue(!appKeyMatches(safari, "Safar"))
        val chrome = FrontmostAppInfo("Google Chrome", path = "C:\\Program Files\\Google\\Chrome\\chrome.exe")
        assertTrue(appKeyMatches(chrome, "chrome"))
        assertTrue(appKeyMatches(chrome, "Chrome.exe"))
        assertNull(exeName("/Applications/Safari.app"))
    }
}
