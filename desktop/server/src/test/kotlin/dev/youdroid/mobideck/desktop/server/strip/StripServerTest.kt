package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.FakeFrontmostApp
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingLevelControl
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.images.ImageLoader
import dev.youdroid.mobideck.desktop.server.images.encodeRgbaPng
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.code
import dev.youdroid.mobideck.desktop.server.session.str
import dev.youdroid.mobideck.desktop.server.session.type
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * End-to-end v1.2 Touch strip and v1.4 follow-the-app over a real WebSocket through the companion:
 * fake frontmost app, fake volume / brightness, recording runner and a fake icon loader. Nothing here
 * touches the OS. Port of desktop-companion/src/server-strip.test.ts and server-follow.test.ts.
 */
class StripServerTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val root = Files.createTempDirectory("mobideck-strip-")
    private val home = root.resolve("home")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runner = RecordingActionRunner()
    private val levels = RecordingLevelControl()
    private val frontmost = FakeFrontmostApp()
    private val icon = encodeRgbaPng(4, 4, ByteArray(64) { 200.toByte() })
    private val iconHash = MessageDigest.getInstance("SHA-256").digest(icon).joinToString("") { "%02x".format(it) }
    private val safari = FrontmostAppInfo("Safari", "com.apple.Safari", "/Applications/Safari.app", pid = 501)
    private lateinit var companion: DesktopCompanion

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        if (::companion.isInitialized) companion.stop()
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private fun profileJson(touchStrip: String? = null, followApps: String? = null): String {
        val extra = listOfNotNull(touchStrip?.let { """"touchStrip":$it""" }, followApps?.let { """"followApps":$it""" })
        return """{"name":"Test","columns":2,"rows":1,"pages":[
            {"id":"main","name":"Main","keys":[{"id":"say-hi","slot":0,"label":"Hi","action":{"type":"text","text":"hi"}}]},
            {"id":"browser","name":"Browser","keys":[]}]${extra.joinToString("") { ",$it" }}}"""
    }

    private fun writeProfile(text: String) {
        Files.createDirectories(home)
        Files.writeString(home.resolve("profile.json"), text)
    }

    private suspend fun start(profile: String = profileJson()): Int {
        writeProfile(profile)
        companion = DesktopCompanion(
            config = ServerConfig(port = ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1"),
            edges = CompanionEdges(
                ReferenceCommandBuilder(),
                runner,
                FakeDiscovery(),
                platform = Platform.Mac,
                imageLoader = ImageLoader { source -> if (source.id.contains("Safari.app")) icon else throw IllegalStateException("no icon") },
                levelControl = levels,
                frontmostApp = frontmost,
            ),
            scope = scope,
            reloadIntervalMs = 50,
            handshakeTimeoutMs = 2_000,
        )
        companion.start()
        return assertIs<ServerStatus.Running>(companion.status.value).port
    }

    private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(10) }

    /** Pairs; returns the client and the first strip (right after the layout, before `profiles`). */
    private suspend fun pair(port: Int): Pair<TestWsClient, JsonObject> {
        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        assertEquals("welcome", client.next().type)
        assertEquals("layout", client.next().type)
        val strip = client.next()
        assertEquals("strip", strip.type)
        assertEquals("profiles", client.next().type)
        return client to strip
    }

    private suspend fun press(client: TestWsClient, keyId: String): List<JsonObject> {
        client.send("""{"type":"press","keyId":"$keyId","requestId":"r-$keyId"}""")
        val out = mutableListOf<JsonObject>()
        while (true) {
            val message = client.next()
            out += message
            if (message.type == "pressResult") return out
        }
    }

    /** Next message of [type], skipping others (strip refreshes, slider echoes). */
    private suspend fun nextOf(client: TestWsClient, type: String): JsonObject {
        while (true) {
            val message = client.next()
            if (message.type == type) return message
        }
    }

    private fun lastArgs(): String = runner.runs.last().first().args.joinToString(" ")

    private fun JsonObject.ids(field: String) = this[field]!!.jsonArray.map { it.jsonObject.str("id") }

    @Test
    fun `sends the strip after the layout, watchers run only while a phone is connected`(): Unit = runBlocking {
        val port = start()
        assertFalse(frontmost.watching)
        assertFalse(levels.watching)
        val (client, first) = pair(port)
        assertEquals(JsonNull, first["app"])
        assertEquals(Json.parseToJsonElement("""{"kind":"button","id":"strip:esc","label":"esc","icon":"escape"}"""), first["escape"])
        assertEquals(true, first["functionKeys"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(listOf("strip:brightness", "strip:volume", "strip:mute", "strip:playPause"), first.ids("controls"))
        assertFalse("action" in first.toString())
        waitUntil { frontmost.watching && levels.watching }
        client.close()
        waitUntil { !frontmost.watching && !levels.watching }
    }

    @Test
    fun `follows the frontmost app - new strip with the app name, then with its icon served by getImage`(): Unit = runBlocking {
        val (client) = pair(start())
        waitUntil { frontmost.watching }
        frontmost.bringToFront(safari)
        val withoutIcon = client.next()
        assertEquals("strip", withoutIcon.type)
        assertEquals(Json.parseToJsonElement("""{"name":"Safari"}"""), withoutIcon["app"])
        assertEquals("strip:back", withoutIcon.ids("items").first())
        val withIcon = client.next()
        assertEquals(Json.parseToJsonElement("""{"name":"Safari","image":"$iconHash"}"""), withIcon["app"])
        client.send("""{"type":"getImage","hash":"$iconHash"}""")
        val image = client.next()
        assertEquals("image", image.type)
        assertTrue(Base64.getDecoder().decode(image.str("data")).contentEquals(icon))
        // The same app again is not a change.
        frontmost.bringToFront(safari.copy())
        client.send("""{"type":"getImage","hash":"${"f".repeat(64)}"}""")
        assertEquals("UNKNOWN_IMAGE", client.next().code)
    }

    @Test
    fun `press resolves strip and fn ids against the current strip, UNKNOWN_KEY otherwise`(): Unit = runBlocking {
        val (client) = pair(start())
        waitUntil { frontmost.watching }
        frontmost.bringToFront(FrontmostAppInfo("Firefox"))
        assertEquals("strip", client.next().type)

        var replies = press(client, "strip:back")
        assertEquals(true, replies.last()["ok"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("strip:back", replies.last().str("keyId"))
        assertTrue("keystroke \"[\" using {command down}" in lastArgs(), lastArgs())
        press(client, "strip:esc")
        assertTrue("key code 53" in lastArgs(), lastArgs())
        press(client, "fn:f5")
        assertTrue("key code 96" in lastArgs(), lastArgs())
        press(client, "strip:mute")
        assertTrue("output muted" in lastArgs(), lastArgs())

        // Finder's "Quick Look" is not in Firefox's strip; fn:f13 is never a function key here.
        for (id in listOf("strip:quick-look", "fn:f13", "strip:volume", "strip:")) {
            replies = press(client, id)
            assertEquals("UNKNOWN_KEY", replies.first().code, id)
            assertEquals("false", replies.last()["ok"]!!.jsonPrimitive.content, id)
        }
        // A hold on a strip item is refused; profile keys still work and never resolve against the strip.
        client.send("""{"type":"press","keyId":"strip:back","requestId":"h","gesture":"hold"}""")
        val hold = nextOf(client, "pressResult")
        assertEquals("false", hold["ok"]!!.jsonPrimitive.content)
        assertEquals("Strip items only react to a tap", hold.str("message"))
        assertEquals("true", press(client, "say-hi").last()["ok"]!!.jsonPrimitive.content)
    }

    @Test
    fun `emoji scrubber entries type their emoji`(): Unit = runBlocking {
        val (client) = pair(start())
        waitUntil { frontmost.watching }
        frontmost.bringToFront(FrontmostAppInfo("Messages", "com.apple.MobileSMS"))
        val scrubber = client.next()["items"]!!.jsonArray[0].jsonObject
        assertEquals("scrubber", scrubber.str("kind"))
        val entry = scrubber["items"]!!.jsonArray[2].jsonObject
        press(client, entry.str("id")!!)
        assertEquals(entry.str("glyph"), runner.runs.last().first().env["MD_TEXT"])
    }

    @Test
    fun `slide clamps, applies, echoes sliderValue, and external changes are pushed`(): Unit = runBlocking {
        val (client) = pair(start())
        client.send("""{"type":"slide","id":"strip:volume","value":1.4}""")
        assertEquals(Json.parseToJsonElement("""{"type":"sliderValue","id":"strip:volume","value":1.0}"""), client.next())
        assertEquals(listOf(SliderId.Volume to 1.0), levels.applied)

        client.send("""{"type":"slide","id":"strip:brightness","value":0.75}""")
        assertEquals(Json.parseToJsonElement("""{"type":"sliderValue","id":"strip:brightness","value":0.75}"""), client.next())
        assertEquals(RecordingLevelControl.Apply(SliderId.Brightness, 0.75, 0.5), levels.applies.last())

        waitUntil { levels.watching }
        delay(SliderController.READING_GRACE_MS + 100) // past the post-apply grace period
        levels.emit(mapOf(SliderId.Volume to 0.25)) // volume keys pressed on the computer
        assertEquals(Json.parseToJsonElement("""{"type":"sliderValue","id":"strip:volume","value":0.25}"""), client.next())
    }

    @Test
    fun `slide errors - unknown slider UNKNOWN_KEY (stays open), more than 30 per second RATE_LIMITED`(): Unit = runBlocking {
        val (client) = pair(start())
        client.send("""{"type":"slide","id":"strip:mute","value":0.5}""")
        assertEquals("UNKNOWN_KEY", client.next().code)
        client.send("""{"type":"slide","id":"strip:nope","value":0.5}""")
        assertEquals("UNKNOWN_KEY", client.next().code)

        delay(1_050) // the slides above count toward the 1 s window
        val gate = CompletableDeferred<Unit>()
        levels.gate = gate
        for (i in 0 until 31) client.send("""{"type":"slide","id":"strip:volume","value":${i / 100.0}}""")
        assertEquals("RATE_LIMITED", client.next().code)
        levels.gate = null
        gate.complete(Unit)
        // Coalesced: the first slide, then only the latest of the accepted ones.
        val echo = client.next()
        assertEquals("sliderValue", echo.type)
        assertEquals(0.29, echo["value"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        assertEquals(2, levels.applied.size)
        assertEquals(0.0, levels.applied[0].second, 1e-6)
        assertEquals(0.29, levels.applied[1].second, 1e-6)
        delay(1_050)
        client.send("""{"type":"slide","id":"strip:nope","value":0.5}""")
        assertEquals("UNKNOWN_KEY", nextOf(client, "error").code, "the socket stays open")
    }

    @Test
    fun `slide before authentication closes with NOT_AUTHENTICATED`(): Unit = runBlocking {
        val client = TestWsClient.connect(start())
        client.send("""{"type":"slide","id":"strip:volume","value":0.5}""")
        assertEquals("NOT_AUTHENTICATED", client.next().code)
        assertEquals(4001, client.closedCode())
    }

    @Test
    fun `a profile reload re-sends the strip only when it changed, disabling sends an empty strip`(): Unit = runBlocking {
        val (client) = pair(start())
        waitUntil { frontmost.watching }
        writeProfile(profileJson().replace("\"Hi\"", "\"Hello\"")) // keys changed, strip didn't
        assertEquals("layout", client.next().type)
        // The next strip is the changed one: the key edit above sent none.
        writeProfile(profileJson("""{"escape":false,"controls":["volume"]}"""))
        val changed = nextOf(client, "strip")
        assertEquals(JsonNull, changed["escape"])
        assertEquals(listOf("strip:volume"), changed.ids("controls"))
        assertEquals("UNKNOWN_KEY", press(client, "strip:esc").first().code)

        writeProfile(profileJson("""{"enabled":false}"""))
        assertEquals(Json.parseToJsonElement("""{"type":"strip","app":null,"escape":null,"items":[],"controls":[],"functionKeys":false}"""), nextOf(client, "strip"))
        waitUntil { !frontmost.watching }
        assertEquals("UNKNOWN_KEY", press(client, "fn:f1").first().code)
    }

    @Test
    fun `per-app items from the profile override the built-in defaults`(): Unit = runBlocking {
        val (client) = pair(
            start(profileJson("""{"apps":{"Safari":[{"id":"reader","label":"Reader","icon":"file","action":{"type":"hotkey","keys":["cmd","shift","r"]}}]}}""")),
        )
        waitUntil { frontmost.watching }
        frontmost.bringToFront(safari)
        var message = nextOf(client, "strip")
        while (message["app"]!!.jsonObject["image"] == null) message = nextOf(client, "strip")
        assertEquals(listOf("strip:reader"), message.ids("items"))
        press(client, "strip:reader")
        assertTrue("keystroke \"r\" using {command down, shift down}" in lastArgs(), lastArgs())
    }

    @Test
    fun `strip button images resolve with the profile and are served by getImage`(): Unit = runBlocking {
        val (_, first) = pair(
            start(profileJson("""{"items":[{"id":"web","label":"Web","image":"app:/Applications/Safari.app","action":{"type":"text","text":"w"}}]}""")),
        )
        assertEquals(iconHash, first["items"]!!.jsonArray.first { it.jsonObject.str("id") == "strip:web" }.jsonObject.str("image"))
    }

    @Test
    fun `follow - showPage after the layout when a phone connects, then on every mapped app switch, one shared watcher`(): Unit = runBlocking {
        val port = start(profileJson(followApps = """{"apps":[{"match":"Safari","page":"browser"}],"defaultPage":"main"}"""))
        // The strip already knows Safari is in front (the window's preview is open).
        companion.strip.holdPreview(true)
        waitUntil { frontmost.watching }
        frontmost.bringToFront(FrontmostAppInfo("Safari", "com.apple.Safari"))
        waitUntil { companion.strip.preview.value.message.appOrNull()?.name == "Safari" }

        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}","features":["folders","followApp"]}""")
        val seen = mutableListOf<JsonObject>()
        while (seen.none { it.type == "showPage" }) seen += client.next()
        val types = seen.map { it.type }
        assertEquals("welcome", types.first())
        assertTrue(types.indexOf("layout") < types.indexOf("showPage"), "layout first: $types")
        assertEquals(Json.parseToJsonElement("""{"type":"showPage","pageId":"browser","reason":"app","app":"Safari"}"""), seen.last())
        assertEquals(1, frontmost.starts, "the strip and follow share one watcher")

        frontmost.bringToFront(FrontmostAppInfo("Notes", "com.apple.Notes"))
        assertEquals(Json.parseToJsonElement("""{"type":"showPage","pageId":"main","reason":"app","app":"Notes"}"""), nextOf(client, "showPage"))
        companion.strip.holdPreview(false)
        client.close()
        waitUntil { !frontmost.watching }
    }
}
