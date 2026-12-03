package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.images.ImageLoadException
import dev.youdroid.mobideck.desktop.server.images.encodeRgbaPng
import dev.youdroid.mobideck.desktop.server.images.sha256Hex
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.protocol.WireProfileSummary
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume

/**
 * Ports profiles/manager.test.ts: the switcher, deck file export / import and the window-facing
 * manager against a temp data folder holding a copy of the example profile. Nothing runs: shell /
 * openApp actions are only listed.
 */
class DeckManagerTest {
    private val homes = mutableListOf<Path>()
    private val png = encodeRgbaPng(4, 4, ByteArray(64) { 7 })
    private val pngHash = sha256Hex(png)

    @AfterTest
    fun cleanUp() = homes.forEach { it.toFile().deleteRecursively() }

    private inner class Setup(val dir: Path = exampleHome().also { homes.add(it) }) {
        val library = DeckLibrary(dir)
        var active: String? = null
        val activated = mutableListOf<Pair<String, ProfileConfig>>()
        val switcher = DeckSwitcher(
            library,
            object : ActiveDeckSetting {
                override fun get() = active

                override fun set(id: String?) {
                    active = id
                }
            },
        ) { id, config ->
            // Suspends mid-publish, as the real one does, so overlapping selects would interleave.
            kotlinx.coroutines.delay(5)
            synchronized(activated) { activated += id to config }
        }
        val clock = FakeClock(1_000_000)
        val loads = mutableListOf<String>()
        private var tokens = 0
        val manager = DeckManager(
            library,
            switcher,
            loadImage = { spec ->
                loads += spec
                if ("missing" in spec) throw ImageLoadException("file not found")
                png
            },
            clock = clock,
            io = Dispatchers.Unconfined,
            newToken = { "token-${++tokens}" },
        )
        var notifications = 0

        init {
            switcher.subscribe { notifications++ }
        }
    }

    // ---- switcher ----

    @Test
    fun `starts on the default deck and switches, persisting and publishing`() : Unit = runBlocking {
        val s = Setup()
        assertEquals("default", s.switcher.activeId())
        assertIs<ProfileOutcome.Done>(s.manager.create("Coding"))
        assertEquals(1, s.notifications, "the list changed")
        assertEquals(listOf(WireProfileSummary("default", "My Deck"), WireProfileSummary("coding", "Coding")), s.switcher.list())

        assertEquals(SelectOutcome.Ok, s.switcher.select("coding"))
        assertEquals("coding", s.switcher.activeId())
        assertEquals("coding", s.active)
        assertEquals("Coding", s.activated.last().second.name)
        assertEquals(2, s.notifications)

        assertEquals(SelectOutcome.Ok, s.switcher.select("coding"), "selecting the active deck is a no-op")
        assertEquals(1, s.activated.size)

        assertEquals(SelectOutcome.Ok, s.switcher.select("default"))
        assertNull(s.active, "the default deck is stored as \"no activeProfile\"")
    }

    @Test
    fun `answers UnknownProfile for unknown or malformed ids and Failed for a broken deck`() : Unit = runBlocking {
        val s = Setup()
        assertIs<SelectOutcome.Failed>(s.switcher.select("nope"))
        assertEquals(SelectOutcome.Code.UnknownProfile, assertIs<SelectOutcome.Failed>(s.switcher.select("../profile")).code)
        s.library.create("Will break")
        Files.writeString(s.dir.resolve("profiles/will-break.json"), """{ "name": "Will break" }""")
        assertEquals(SelectOutcome.Code.Failed, assertIs<SelectOutcome.Failed>(s.switcher.select("will-break")).code)
        assertEquals("default", s.switcher.activeId())
        assertFalse(s.switcher.list().any { it.id == "will-break" }, "invalid decks are not offered")
    }

    @Test
    fun `serialises quick switches`() : Unit = runBlocking {
        val s = Setup()
        s.manager.create("A")
        s.manager.create("B")
        val results = listOf("a", "b", "a").map { id -> async { s.switcher.select(id) } }.awaitAll()
        assertTrue(results.all { it == SelectOutcome.Ok })
        assertEquals("a", s.switcher.activeId())
        assertEquals(listOf("a", "b", "a"), s.activated.map { it.first })
    }

    @Test
    fun `falls back to the default deck when the active file disappears`() : Unit = runBlocking {
        val s = Setup()
        s.manager.create("Gone")
        s.switcher.select("gone")
        assertEquals(s.dir.resolve("profiles/gone.json"), s.switcher.activePath())
        Files.delete(s.library.pathFor("gone")!!)
        assertEquals("default", s.switcher.activeId())
        assertEquals(s.dir.resolve(PROFILE_FILE), s.switcher.activePath())
    }

    // ---- manager ----

    @Test
    fun `renames, duplicates and deletes - deleting the active deck switches to the default first`() : Unit = runBlocking {
        val s = Setup()
        val created = assertIs<ProfileOutcome.Done>(s.manager.create("Stream"))
        s.manager.select(created.id)
        assertEquals("stream", s.manager.profiles.value.active)
        assertIs<ProfileOutcome.Done>(s.manager.rename("stream", "Streaming"))
        assertEquals("Streaming", s.manager.profiles.value.profiles.single { it.id == "stream" }.name)
        assertIs<ProfileOutcome.Done>(s.manager.duplicate("stream", "Streaming copy"))
        assertEquals(3, s.manager.profiles.value.profiles.size)

        assertIs<ProfileOutcome.Done>(s.manager.remove("stream"))
        assertEquals("default", s.switcher.activeId())
        assertEquals("default", s.activated.last().first)
        assertIs<ProfileOutcome.Failed>(s.manager.remove("default"))
        assertIs<ProfileOutcome.Failed>(s.manager.remove("../evil"), "window input is re-checked")
        assertEquals(
            listOf(Triple("default", true, true), Triple("streaming-copy", false, false)),
            s.manager.profiles.value.profiles.map { Triple(it.id, it.active, it.isDefault) },
        )
    }

    @Test
    fun `a new deck takes the active deck's grid`() : Unit = runBlocking {
        val s = Setup()
        val done = assertIs<ProfileOutcome.Done>(s.manager.create("Grid"))
        val config = (s.library.load(done.id) as dev.youdroid.mobideck.desktop.server.deck.ConfigResult.Ok).config
        val example = (s.library.load("default") as dev.youdroid.mobideck.desktop.server.deck.ConfigResult.Ok).config
        assertEquals(example.columns to example.rows, config.columns to config.rows)
        assertEquals(listOf("main"), config.pages.map { it.id })
    }

    @Test
    fun `exports a deck with embedded images and no local paths, and imports it back`() : Unit = runBlocking {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val s = Setup()
        val profile = Json.parseToJsonElement(Files.readString(s.dir.resolve(PROFILE_FILE))).jsonObject
        val page0 = profile["pages"]!!.jsonArray[0].jsonObject
        val keys = page0["keys"]!!.jsonArray.mapIndexed { i, key ->
            val image = when (i) {
                0 -> "/Users/someone/Pictures/secret-name.png"
                1 -> "app:Spotify"
                2 -> "~/missing.png"
                else -> null
            }
            if (image == null) key else JsonObject(key.jsonObject + ("image" to JsonPrimitive(image)))
        }
        val strip = Json.parseToJsonElement(
            """{"items":[{"id":"run","label":"Run","image":"icons/run.png","action":{"type":"shell","command":"make"}}],
               "apps":{"Safari":[{"id":"shot","label":"Shot","image":"/Users/someone/Pictures/secret-name.png","action":{"type":"openApp","app":"Screenshot"}}]}}""",
        )
        val pages = JsonArray(listOf(JsonObject(page0 + ("keys" to JsonArray(keys)))) + profile["pages"]!!.jsonArray.drop(1))
        Files.writeString(s.dir.resolve(PROFILE_FILE), JsonObject(profile + ("pages" to pages) + ("touchStrip" to strip)).toString())

        val exported = assertIs<ExportOutcome.Exported>(s.manager.exportDeck("default")).export
        assertEquals("My-Deck.mobideck.json", exported.fileName)
        assertEquals(1, exported.images, "identical pictures are stored once")
        assertTrue(exported.warnings.single().startsWith("pages[0].keys[2].image: image left out"), exported.warnings.toString())
        assertFalse(Regex("someone|secret-name|icons/run").containsMatchIn(exported.text), "no local paths leave this computer")
        assertTrue("icons/run.png" in s.loads)
        val deck = Json.parseToJsonElement(exported.text).jsonObject
        assertEquals("mobideck-deck", deck["format"]!!.jsonPrimitive.content)
        assertNull(deck["pages"])
        val exportedKeys = deck["profile"]!!.jsonObject["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray
        assertEquals("bundle:$pngHash", exportedKeys[0].jsonObject["image"]!!.jsonPrimitive.content)
        assertEquals("app:Spotify", exportedKeys[1].jsonObject["image"]!!.jsonPrimitive.content)
        assertFalse("image" in exportedKeys[2].jsonObject)
        assertEquals(
            "bundle:$pngHash",
            deck["profile"]!!.jsonObject["touchStrip"]!!.jsonObject["apps"]!!.jsonObject["Safari"]!!.jsonArray[0].jsonObject["image"]!!.jsonPrimitive.content,
        )
        assertNull(deck["activeProfile"])
        assertNull(deck["clipboardHistory"])

        val preview = assertIs<ImportPreviewOutcome.Ready>(s.manager.previewImport(exported.text)).preview
        assertEquals("My Deck", preview.name)
        assertEquals(1, preview.images)
        assertEquals(
            listOf(
                Triple(RiskyAction.Kind.Shell, "touchStrip.items[0].action", "make"),
                Triple(RiskyAction.Kind.OpenApp, "touchStrip.apps[\"Safari\"][0].action", "Screenshot"),
            ),
            preview.risky.filter { it.path.startsWith("touchStrip") }.map { Triple(it.kind, it.path, it.detail) },
        )
        assertTrue(preview.risky.any { it.path == "pages[1].keys[0].action.mac" && it.kind == RiskyAction.Kind.OpenApp }, preview.risky.toString())
        assertFalse(Files.exists(s.dir.resolve("images")), "a preview writes nothing")

        assertIs<ProfileOutcome.Failed>(s.manager.commitImport(preview.token, acceptRisky = false), "risky actions need explicit confirmation")
        val imported = assertIs<ProfileOutcome.Done>(s.manager.commitImport(preview.token, acceptRisky = true))
        assertEquals("my-deck", imported.id)
        assertEquals("default", s.manager.profiles.value.active, "an import never switches decks")
        val imagePath = s.dir.resolve("images/$pngHash.png")
        assertContentEquals(png, Files.readAllBytes(imagePath))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(imagePath)))
        val saved = Json.parseToJsonElement(Files.readString(s.dir.resolve("profiles/my-deck.json"))).jsonObject
        assertEquals("images/$pngHash.png", saved["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray[0].jsonObject["image"]!!.jsonPrimitive.content)
        assertIs<ProfileOutcome.Failed>(s.manager.commitImport(preview.token, acceptRisky = true), "tokens are single-use")
    }

    @Test
    fun `import tokens expire and must come from a preview`() : Unit = runBlocking {
        val s = Setup()
        assertIs<ProfileOutcome.Failed>(s.manager.commitImport("made-up", true))
        val deck = """{"format":"mobideck-deck","version":1,"profile":{"name":"Tiny","columns":1,"rows":1,"pages":[{"id":"p","name":"P","keys":[]}]},"images":{}}"""
        val preview = assertIs<ImportPreviewOutcome.Ready>(s.manager.previewImport(deck)).preview
        assertEquals(0, preview.risky.size)
        s.clock.now += DeckManager.IMPORT_TOKEN_TTL_MS + 1
        assertEquals(ProfileOutcome.Failed(DeckManager.IMPORT_EXPIRED), s.manager.commitImport(preview.token, false))
    }

    @Test
    fun `rejects malformed, oversized and tampered deck files`() : Unit = runBlocking {
        val s = Setup()
        assertIs<ImportPreviewOutcome.Failed>(s.manager.previewImport("not json"))
        assertIs<ImportPreviewOutcome.Failed>(s.manager.previewImport("x".repeat(8 * 1024 * 1024 + 1)))
        val other = java.util.Base64.getEncoder().encodeToString(encodeRgbaPng(4, 4, ByteArray(64) { 8 }))
        val tampered = """{"format":"mobideck-deck","version":1,"profile":{"name":"T","columns":1,"rows":1,"pages":[{"id":"p","name":"P","keys":[
            {"id":"k","slot":0,"label":"K","image":"bundle:$pngHash","action":{"type":"text","text":"x"}}]}]},"images":{"$pngHash":"$other"}}"""
        val failed = assertIs<ImportPreviewOutcome.Failed>(s.manager.previewImport(tampered))
        assertTrue(failed.message.contains("do not match their hash"), failed.message)
    }

    @Test
    fun `exportDeck output always passes the import validator`() : Unit = runBlocking {
        val profile = Json.parseToJsonElement(dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion.bundledExampleProfile()).jsonObject
        val result = assertIs<DeckExportResult.Ok>(exportDeck(profile, { png }, Instant.parse("2026-12-01T10:00:00Z")))
        assertIs<BundleResult.Ok>(parseDeckBundle(result.text))
        assertEquals("2026-12-01T10:00:00.000Z", Json.parseToJsonElement(result.text).jsonObject["exportedAt"]!!.jsonPrimitive.content)
        assertEquals("Uni-Stream-Deck.mobideck.json", deckFileName("Ünï  Stream / Deck!"))
        assertEquals("deck.mobideck.json", deckFileName("???"))
    }

    @Test
    fun `an invalid deck can't be exported`() : Unit = runBlocking {
        val s = Setup()
        Files.createDirectories(s.dir.resolve(PROFILES_DIR))
        Files.writeString(s.dir.resolve("profiles/broken.json"), """{"name":"Broken"}""")
        s.manager.refresh()
        assertFalse(s.manager.profiles.value.profiles.single { it.id == "broken" }.valid)
        assertEquals(ExportOutcome.Failed("This deck has errors; fix them before exporting it."), s.manager.exportDeck("broken"))
    }

    // ---- settings.json activeProfile ----

    @Test
    fun `the active deck is saved as activeProfile, keeping every other key of settings json`() {
        val store = InMemorySettingsStore(JsonDocument.Present(Json.parseToJsonElement("""{"remoteInput":{"enabled":true,"pointerSpeed":1},"future":{"x":1}}""").jsonObject))
        val setting = SettingsActiveDeck(store)
        assertNull(setting.get())
        setting.set("coding")
        assertEquals(
            """{"remoteInput":{"enabled":true,"pointerSpeed":1},"future":{"x":1},"activeProfile":"coding"}""",
            (store.read() as JsonDocument.Present).json.toString(),
        )
        setting.set(null)
        assertEquals("""{"remoteInput":{"enabled":true,"pointerSpeed":1},"future":{"x":1}}""", (store.read() as JsonDocument.Present).json.toString())
        assertEquals("coding", SettingsActiveDeck(InMemorySettingsStore(JsonDocument.Present(Json.parseToJsonElement("""{"activeProfile":"coding"}""").jsonObject))).get())
    }

    @Test
    fun `a broken settings json is never overwritten by a switch`() {
        val store = InMemorySettingsStore()
        store.document = JsonDocument.Invalid("broken")
        val setting = SettingsActiveDeck(store)
        setting.set("coding")
        assertEquals("coding", setting.get())
        assertEquals(JsonDocument.Invalid("broken"), store.read())
    }
}
