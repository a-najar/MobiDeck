package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.images.ImageLoadException
import dev.youdroid.mobideck.desktop.server.images.ImageLoader
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.images.encodeRgbaPng
import dev.youdroid.mobideck.desktop.server.images.sha256Hex
import dev.youdroid.mobideck.desktop.server.profiles.ProfileOutcome
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.code
import dev.youdroid.mobideck.desktop.server.session.str
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import dev.youdroid.mobideck.desktop.server.storage.loadSettings
import dev.youdroid.mobideck.desktop.server.storage.saveSettings
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Ports profiles/companion-profiles.test.ts (decks end to end through the companion) plus key images
 * served to phones. Temp data folder (a copy of the example profile), ephemeral port on 127.0.0.1,
 * fake discovery, runner and image loader: nothing touches ~/.mobideck or runs an OS action.
 */
class CompanionDecksTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val root = Files.createTempDirectory("mobideck-companion-decks-")
    private val home = root.resolve("home")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val companions = mutableListOf<DesktopCompanion>()
    private val icon = encodeRgbaPng(8, 8, ByteArray(256) { 99 })
    private val loaded = mutableListOf<String>()

    private val fakeImages = ImageLoader { source ->
        synchronized(loaded) { loaded += source.id }
        if (source is ImageSource.App && source.app == "Missing") throw ImageLoadException("Application not found: Missing")
        icon
    }

    private fun companion(images: ImageLoader = fakeImages) = DesktopCompanion(
        config = ServerConfig(port = ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1"),
        edges = CompanionEdges(FakeCommandBuilder(), RecordingActionRunner(), FakeDiscovery(), platform = Platform.Mac, imageLoader = images),
        scope = scope,
        reloadIntervalMs = 50,
        handshakeTimeoutMs = 2_000,
    ).also { companions += it }

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        companions.forEach { it.stop() }
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private suspend fun DesktopCompanion.port() = assertIs<ServerStatus.Running>(status.value).port

    private suspend fun TestWsClient.nextOfType(type: String): JsonObject {
        repeat(20) {
            val message = next()
            if (message.type == type) return message
        }
        error("no $type message")
    }

    private suspend fun pair(companion: DesktopCompanion): Triple<TestWsClient, JsonObject, JsonObject> {
        val client = TestWsClient.connect(companion.port())
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}","features":["profiles"]}""")
        val welcome = client.nextOfType("welcome")
        assertTrue(welcome["features"]!!.jsonArray.contains(JsonPrimitive("profiles")))
        return Triple(client, client.nextOfType("layout"), client.nextOfType("profiles"))
    }

    private val JsonObject.profile get() = this["profile"]!!.jsonObject

    @Test
    fun `advertises profiles and sends the deck list after the layout`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        val (_, layout, profiles) = pair(companion)
        assertEquals("default", layout.profile.str("id"))
        assertEquals("""{"type":"profiles","active":"default","profiles":[{"id":"default","name":"My Deck"}]}""", profiles.toString())
    }

    @Test
    fun `selectProfile from a phone switches the deck for every phone and persists it`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        val (client, _, initial) = pair(companion)
        assertEquals(1, initial["profiles"]!!.jsonArray.size)
        assertIs<ProfileOutcome.Done>(companion.profiles.create("Coding"))
        assertEquals(2, client.nextOfType("profiles")["profiles"]!!.jsonArray.size, "the window's new deck reaches the phone")

        client.send("""{"type":"selectProfile","id":"coding"}""")
        val layout = client.nextOfType("layout")
        assertEquals("coding", layout.profile.str("id"))
        assertEquals("Coding", layout.profile.str("name"))
        assertEquals("coding", client.nextOfType("profiles").str("active"))
        assertEquals("coding", loadSettings(FileSettingsStore(home)).settings.activeProfile)
        // The window's state is updated by its own switch listener, which may run after the phones
        // were told: wait for the flow instead of reading a snapshot.
        withTimeout(5_000) { companion.profiles.profiles.first { it.active == "coding" } }
        // The editor follows the active deck.
        withTimeout(5_000) { while ((companion.editor.deck.value as? DeckDocument.Ready)?.config?.name != "Coding") delay(10) }

        client.send("""{"type":"selectProfile","id":"nope"}""")
        assertEquals("UNKNOWN_PROFILE", client.nextOfType("error").code)

        // The watch moved to the active deck's file: editing it reaches the phone.
        val path = home.resolve("profiles/coding.json")
        val json = Json.parseToJsonElement(Files.readString(path)).jsonObject
        val page = JsonObject(json["pages"]!!.jsonArray[0].jsonObject + ("name" to JsonPrimitive("Edited")))
        Files.writeString(path, JsonObject(json + ("pages" to kotlinx.serialization.json.JsonArray(listOf(page)))).toString())
        val edited = client.nextOfType("layout")
        assertEquals("Edited", edited.profile["pages"]!!.jsonArray[0].jsonObject.str("name"))
    }

    @Test
    fun `restarts on the persisted deck, and falls back to profile json if it is gone`(): Unit = runBlocking {
        val first = companion()
        first.start()
        assertIs<ProfileOutcome.Done>(first.profiles.create("Studio"))
        assertIs<ProfileOutcome.Done>(first.profiles.select("studio"))
        first.stop()

        val second = companion()
        second.start()
        assertEquals("Studio", second.currentProfile?.name)
        second.profiles.refresh()
        assertEquals("studio", second.profiles.profiles.value.active)
        second.stop()

        Files.delete(home.resolve("profiles/studio.json"))
        val third = companion()
        third.start()
        assertEquals("My Deck", third.currentProfile?.name)
    }

    @Test
    fun `a broken active deck shows profile json for this run without forgetting the choice`(): Unit = runBlocking {
        val first = companion()
        first.start()
        first.profiles.create("Studio")
        first.profiles.select("studio")
        first.stop()
        Files.writeString(home.resolve("profiles/studio.json"), """{"name":"Studio"}""")

        val second = companion()
        second.start()
        assertEquals("My Deck", second.currentProfile?.name)
        assertEquals("studio", loadSettings(FileSettingsStore(home)).settings.activeProfile, "settings.json is not rewritten")
    }

    @Test
    fun `a settings save from the window never changes the active deck`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        companion.profiles.create("Keep")
        companion.profiles.select("keep")
        val store = FileSettingsStore(home)
        val settings = loadSettings(store).settings
        saveSettings(store, settings.copy(remoteInput = settings.remoteInput.copy(pointerSpeed = 2.0)))
        assertEquals("keep", loadSettings(store).settings.activeProfile)
        companion.profiles.refresh()
        assertEquals("keep", companion.profiles.profiles.value.active)
    }

    @Test
    fun `key images - an app key added to a switched-to deck reaches the phone with its icon`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        val (client, _, _) = pair(companion)
        assertIs<ProfileOutcome.Done>(companion.profiles.create("Coding"))
        assertIs<ProfileOutcome.Done>(companion.profiles.select("coding"))
        assertEquals("coding", client.nextOfType("layout").profile.str("id"))
        withTimeout(5_000) { while ((companion.editor.deck.value as? DeckDocument.Ready)?.config?.name != "Coding") delay(10) }

        assertIs<dev.youdroid.mobideck.desktop.server.editor.EditResult.Applied>(
            companion.editor.apply(
                dev.youdroid.mobideck.desktop.server.editor.ProfileEdit.AddApp(
                    "main", dev.youdroid.mobideck.desktop.server.editor.AppChoice("Safari", "/Applications/Safari.app"),
                ),
            ),
        )
        val layout = client.nextOfType("layout")
        val key = layout.profile["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray.map { it.jsonObject }.single { it.str("label") == "Safari" }
        assertEquals(sha256Hex(icon), key.str("image"))
    }

    @Test
    fun `key images - openApp keys get their app icon, phones fetch it with getImage, failures are left out`(): Unit = runBlocking {
        Files.createDirectories(home)
        Files.writeString(
            home.resolve("profile.json"),
            """{"name":"Pics","columns":3,"rows":1,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"safari","slot":0,"label":"Safari","action":{"type":"openApp","app":"Safari"}},
              {"id":"missing","slot":1,"label":"Gone","action":{"type":"openApp","app":"Missing"}},
              {"id":"plain","slot":2,"label":"Text","action":{"type":"text","text":"x"}}]}]}""",
        )
        val companion = companion()
        companion.start()
        val (client, layout, _) = pair(companion)
        val keys = layout.profile["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray.map { it.jsonObject }
        val hash = sha256Hex(icon)
        assertEquals(listOf(hash, null, null), keys.map { it.str("image") })

        client.send("""{"type":"getImage","hash":"$hash"}""")
        val image = client.nextOfType("image")
        assertEquals("image/png", image.str("mime"))
        assertContentEquals(icon, Base64.getDecoder().decode(image.str("data")))
        client.send("""{"type":"getImage","hash":"${"0".repeat(64)}"}""")
        assertEquals("UNKNOWN_IMAGE", client.nextOfType("error").code)

        // The window gets the same picture through ImagesApi.
        val source = assertNotNull(companion.images.sourceFor(companion.currentProfile!!.findKey("safari")!!))
        assertContentEquals(icon, companion.images.load(source)?.png)
        assertEquals(null, companion.images.load(ImageSource.App("Missing")))
    }

    private suspend fun DesktopCompanion.awaitEditorDeck(name: String) =
        withTimeout(5_000) { while ((editor.deck.value as? DeckDocument.Ready)?.config?.name != name) delay(10) }

    @Test
    fun `review - an outside edit and a Decks rename reach the editor, so the next edit is not a conflict`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        companion.editor.reload() // the window's first load
        companion.awaitEditorDeck("My Deck")
        // A hand edit of profile.json.
        val path = home.resolve("profile.json")
        val json = Json.parseToJsonElement(Files.readString(path)).jsonObject
        Files.writeString(path, JsonObject(json + ("name" to JsonPrimitive("Hand edited"))).toString())
        companion.awaitEditorDeck("Hand edited")
        assertIs<EditResult.Applied>(companion.editor.apply(ProfileEdit.AddPage("After hand edit")))

        // A rename of the active deck in Settings › Decks.
        assertIs<ProfileOutcome.Done>(companion.profiles.create("Coding"))
        assertIs<ProfileOutcome.Done>(companion.profiles.select("coding"))
        companion.awaitEditorDeck("Coding")
        assertIs<ProfileOutcome.Done>(companion.profiles.rename("coding", "Renamed"))
        companion.awaitEditorDeck("Renamed")
        assertIs<EditResult.Applied>(companion.editor.apply(ProfileEdit.AddPage("After rename")))
    }

    @Test
    fun `review - deleting the active deck's file outside the app moves phones and the editor to the default deck`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        val (client, _, _) = pair(companion)
        assertIs<ProfileOutcome.Done>(companion.profiles.create("Streaming"))
        assertIs<ProfileOutcome.Done>(companion.profiles.select("streaming"))
        assertEquals("streaming", client.nextOfType("layout").profile.str("id"))
        companion.awaitEditorDeck("Streaming")

        Files.delete(home.resolve("profiles/streaming.json"))

        assertEquals("default", client.nextOfType("layout").profile.str("id"), "phones get the deck that is active now")
        val profiles = client.nextOfType("profiles")
        assertEquals("default", profiles.str("active"))
        assertTrue(profiles["profiles"]!!.jsonArray.none { it.jsonObject.str("id") == "streaming" })
        companion.awaitEditorDeck("My Deck")
        assertEquals("default", (companion.editor.deck.value as DeckDocument.Ready).deckId)
    }

    @Test
    fun `export and import round trip through the companion's decks`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        val export = assertIs<dev.youdroid.mobideck.desktop.server.profiles.ExportOutcome.Exported>(companion.profiles.exportDeck("default")).export
        val preview = assertIs<dev.youdroid.mobideck.desktop.server.profiles.ImportPreviewOutcome.Ready>(companion.profiles.previewImport(export.text)).preview
        assertIs<ProfileOutcome.Done>(companion.profiles.commitImport(preview.token, acceptRisky = true))
        companion.profiles.refresh()
        assertEquals(listOf("default", "my-deck"), companion.profiles.profiles.value.profiles.map { it.id })
    }
}
