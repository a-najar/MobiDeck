package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.ActionPreparer
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

/**
 * The companion end to end with a FAKE clipboard in a temp MOBIDECK_HOME: the switch is read from
 * settings.json at start, copies made while a phone is connected become paste keys (D4), the window's
 * switch reaches the running server, and stop forgets the items.
 */
class CompanionClipboardTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val root = Files.createTempDirectory("mobideck-clipboard-")
    private val home = root.resolve("home")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runner = RecordingActionRunner()
    private val clip = FakeClipboard(pollIntervalMs = 20)
    private lateinit var companion: DesktopCompanion

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        if (::companion.isInitialized) companion.stop()
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private fun start(settings: String?, edge: Clipboard = clip): Int = runBlocking {
        Files.createDirectories(home)
        Files.writeString(
            home.resolve("profile.json"),
            """{"name":"Clips","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"clip-1","slot":0,"label":"Clip 1","action":{"type":"pasteClip","index":0}},
              {"id":"sig","slot":1,"label":"Sig","action":{"type":"snippet","snippet":"sig"}}]}],
              "snippets":[{"id":"sig","name":"Sig","text":"[{clipboard}]"}]}""",
        )
        settings?.let { Files.writeString(home.resolve("settings.json"), it) }
        companion = DesktopCompanion(
            config = ServerConfig(port = ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1"),
            edges = CompanionEdges(ReferenceCommandBuilder(), runner, FakeDiscovery(), platform = Platform.Mac, clipboard = edge),
            scope = scope,
            handshakeTimeoutMs = 2_000,
        )
        companion.start()
        assertIs<ServerStatus.Running>(companion.status.value).port
    }

    private suspend fun connect(port: Int): TestWsClient {
        val client = TestWsClient.connect(port)
        val code = withTimeout(5_000) {
            var code: String? = null
            while (code == null) code = companion.pairingCode.value.also { if (it == null) delay(10) }
            code
        }
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"$code","features":["keyState"]}""")
        assertEquals("welcome", client.next().type)
        assertEquals("layout", client.next().type)
        return client
    }

    private suspend fun TestWsClient.press(keyId: String): JsonObject {
        send("""{"type":"press","keyId":"$keyId","requestId":"r-$keyId"}""")
        while (true) {
            val message = next()
            if (message.type == "pressResult") return message
        }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    @Test
    fun `history on in settings json - a copy becomes the paste key's text and a press types it`(): Unit = runBlocking {
        val port = start("""{"clipboardHistory":{"enabled":true,"maxItems":4}}""")
        assertEquals(ClipboardHistorySettings(enabled = true, maxItems = 4), companion.clipboardHistory.state.value.settings)
        clip.copy("copied on the Mac")
        val phone = connect(port)
        until { companion.clipboardHistory.item(0) == "copied on the Mac" }
        assertTrue(phone.press("clip-1")["ok"]!!.jsonPrimitive.boolean)
        assertEquals("copied on the Mac", runner.runs.last().single().env["MD_TEXT"])
        phone.close()
    }

    @Test
    fun `no native reader (Linux) - history on never polls AWT, which can't see password-manager markers`(): Unit = runBlocking {
        val port = start("""{"clipboardHistory":{"enabled":true,"maxItems":4}}""", edge = SystemClipboard(null, clip))
        clip.copy("a password from KeePassXC")
        val phone = connect(port)
        delay(200)
        assertTrue(clip.polls.isEmpty(), "never polled without a native reader")
        assertNull(companion.clipboardHistory.item(0))
        phone.close()
    }

    @Test
    fun `history off by default - pasteClip answers off but a clipboard snippet still reads the clipboard`(): Unit = runBlocking {
        val port = start(null)
        clip.copy("now")
        val phone = connect(port)
        delay(100)
        assertTrue(clip.polls.isEmpty(), "never polled while off")
        val off = phone.press("clip-1")
        assertFalse(off["ok"]!!.jsonPrimitive.boolean)
        assertEquals(ActionPreparer.CLIPBOARD_OFF, off["message"]!!.jsonPrimitive.content)
        assertTrue(phone.press("sig")["ok"]!!.jsonPrimitive.boolean)
        assertEquals("[now]", runner.runs.last().single().env["MD_TEXT"])
        phone.close()
    }

    @Test
    fun `the window's switch reaches the running server and is kept in settings json`(): Unit = runBlocking {
        val port = start("""{"remoteInput":{"enabled":false,"pointerSpeed":1},"electron":"keep"}""")
        val phone = connect(port)
        clip.copy("after switching on")
        assertEquals(SettingsResult.Saved, companion.clipboardHistory.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 8)))
        until { companion.clipboardHistory.item(0) == "after switching on" }
        val written = Files.readString(home.resolve("settings.json"))
        assertTrue(written.contains("\"electron\"") && written.contains("\"clipboardHistory\""), written)
        assertFalse(written.contains("after switching on"), "items never reach the disk")
        phone.close()
    }

    @Test
    fun `stop forgets the items`(): Unit = runBlocking {
        val port = start("""{"clipboardHistory":{"enabled":true,"maxItems":8}}""")
        clip.copy("secret-ish")
        val phone = connect(port)
        until { companion.clipboardHistory.item(0) != null }
        phone.close()
        companion.stop()
        assertNull(companion.clipboardHistory.item(0))
        assertTrue(companion.clipboardHistory.enabled, "the switch itself stays on")
    }
}
