package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.DeckServer
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.ActionPreparer
import dev.youdroid.mobideck.desktop.server.actions.HelperScripts
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.deck.snippetTemplates
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.fakes.ManualLiveTimer
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.keystate.CoalescingKeyStateHub
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.session.DeckSessions
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import java.nio.file.Files
import java.time.LocalDateTime
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Port of desktop-companion/src/server-clipboard.test.ts: clipboard previews reach only keyState
 * clients; pasteClip and snippet presses become `text` commands (recording runner, FAKE clipboard —
 * nothing here reads this computer's clipboard or types anything). Closes D4 end to end.
 */
class ClipboardSessionsTest {
    private val pairing = PairingService(InMemoryDeviceStore(), FakeClock())
    private val runner = RecordingActionRunner()
    private val timer = ManualLiveTimer()
    private val hub = CoalescingKeyStateHub(timer, timer::nowMillis, minIntervalMs = 0)
    private val clip = FakeClipboard()
    private val store = SettingsClipboardHistoryStore(InMemorySettingsStore(), clip, Dispatchers.Unconfined)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val history = ClipboardHistoryService(store, clip, hub, scope, pollMs = POLL_MS)
    private val clients = mutableListOf<TestWsClient>()
    private lateinit var server: DeckServer

    private val profile = (
        parseConfigText(
            """
            {"name":"Clips","columns":3,"rows":1,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"clip-1","slot":0,"label":"Clip 1","action":{"type":"pasteClip","index":0}},
              {"id":"clip-2","slot":1,"label":"Clip 2","action":{"type":"pasteClip","index":1}},
              {"id":"sig","slot":2,"label":"Sig","action":{"type":"snippet","snippet":"sig"}}
            ]}],
            "snippets":[{"id":"sig","name":"Signature","text":"Cheers 👋 {date} {{ok}} {clipboard}"}]}
            """.trimIndent(),
        ) as ConfigResult.Ok
        ).config

    private fun start() = runBlocking {
        val sessions = DeckSessions(
            identity = ServerIdentity("b1d0c0de-0000-4000-8000-000000000002", "Test Mac"),
            pairing = pairing,
            config = profile,
            execution = ActionExecution(ReferenceCommandBuilder(), runner, Platform.Mac, now = { LocalDateTime.of(2026, 5, 6, 7, 8) }, clipboard = store),
            platform = Platform.Mac,
            handshakeTimeoutMs = 2_000,
            keyStates = hub,
            clipboardHistory = history,
        )
        var attempt = 0
        while (true) {
            server = DeckServer(ServerConfig(port = java.net.ServerSocket(0).use { it.localPort }, home = Files.createTempDirectory("mobideck-clip"), host = "127.0.0.1"), sessions)
            try {
                server.start()
                break
            } catch (e: java.net.BindException) {
                if (++attempt == 5) throw e
            }
        }
    }

    @AfterTest
    fun tearDown() = runBlocking {
        clients.forEach { it.close() }
        if (::server.isInitialized) server.stop()
        history.close()
        scope.cancel()
        hub.close()
    }

    /** A fresh device per connection (re-pairing one device would invalidate its other session). */
    private suspend fun connect(features: String): TestWsClient {
        val client = TestWsClient.connect(server.boundPort!!).also { clients += it }
        client.send("""{"type":"pair","v":1,"deviceId":"${UUID.randomUUID()}","deviceName":"Pixel 9","code":"${pairing.code}","features":$features}""")
        assertEquals("welcome", client.next().type)
        assertEquals("layout", client.next().type)
        return client
    }

    private suspend fun TestWsClient.nextOf(type: String): JsonObject {
        while (true) {
            val message = next()
            if (message.type == type) return message
        }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    private fun typed(index: Int): String? = runner.runs.getOrNull(index)?.singleOrNull()?.env?.get("MD_TEXT")

    @Test
    fun `with history off - no clipboard read, no previews, and a paste answers ok false`() = runBlocking {
        start()
        clip.copy("private")
        val client = connect("""["keyState"]""")
        delay(3 * POLL_MS)
        assertEquals(0, clip.reads)
        assertEquals(0, clip.polls.size)
        client.send("""{"type":"press","keyId":"clip-1","requestId":"r1"}""")
        val result = client.nextOf("pressResult")
        assertFalse(result["ok"]!!.jsonPrimitive.boolean)
        assertEquals(ActionPreparer.CLIPBOARD_OFF, result["message"]!!.jsonPrimitive.content)
        assertTrue(runner.runs.isEmpty())
    }

    @Test
    fun `with history on - previews go only to keyState clients and a tap types the full text`() = runBlocking {
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 8))
        clip.copy("private")
        start()
        val plain = connect("[]")
        val renders = connect("""["keyState"]""")
        until { store.item(0) == "private" }
        clip.copy("A rather long piece of copied text that must never travel whole")
        var state = renders.nextOf("keyState")
        while (!state.toString().contains("A rather")) state = renders.nextOf("keyState")
        val first = state["keys"]!!.jsonArray.map { it.jsonObject }.first { it["id"]!!.jsonPrimitive.content == "clip-1" }
        val label = first["label"]!!.jsonPrimitive.content
        assertTrue(label.length <= 24, state.toString())
        assertFalse(state.toString().contains("never travel whole"))

        plain.send("""{"type":"press","keyId":"clip-1","requestId":"p1"}""")
        val answer = plain.next()
        assertEquals("pressResult", answer.type, "a client without keyState must never get clipboard previews")
        assertTrue(answer["ok"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("-l", "JavaScript", "-e", HelperScripts.MAC_TYPE_TEXT_JXA), runner.runs[0].single().args)
        assertEquals("A rather long piece of copied text that must never travel whole", typed(0))

        // What was on the clipboard when the phone connected is the second item.
        renders.send("""{"type":"press","keyId":"clip-2","requestId":"p2"}""")
        assertTrue(renders.nextOf("pressResult")["ok"]!!.jsonPrimitive.boolean)
        assertEquals("private", typed(1))
    }

    @Test
    fun `a snippet key types its expanded text through the Unicode typing path`() = runBlocking {
        start()
        clip.copy("CLIP")
        val client = connect("[]")
        client.send("""{"type":"press","keyId":"sig","requestId":"s1"}""")
        assertTrue(client.nextOf("pressResult")["ok"]!!.jsonPrimitive.boolean)
        assertEquals("Cheers 👋 2026-05-06 {ok} CLIP", typed(0))
        assertFalse(runner.runs[0].single().args.joinToString(" ").contains("Cheers"))
        assertEquals(1, snippetTemplates(profile.snippets).size)
    }

    @Test
    fun `turning history off clears the previews on the phone`() = runBlocking {
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 8))
        clip.copy("visible")
        start()
        val client = connect("""["keyState"]""")
        until { store.item(0) == "visible" }
        store.saveSettings(ClipboardHistorySettings(enabled = false, maxItems = 8))
        until { hub.snapshot().isEmpty() }
        assertNull(store.item(0))
        // The phone gets id-only entries (clear) for every clipboard key.
        fun cleared(m: JsonObject) = m["keys"]!!.jsonArray.all { it.jsonObject.size == 1 }
        var state = client.nextOf("keyState")
        while (!cleared(state)) state = client.nextOf("keyState")
        assertEquals(listOf("clip-1"), state["keys"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }.sorted())
    }

    @Test
    fun `polling stops when the last phone disconnects`() = runBlocking {
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 8))
        start()
        val client = connect("[]")
        until { clip.polls.isNotEmpty() }
        client.close()
        clients.remove(client)
        delay(2 * POLL_MS)
        val polls = clip.polls.size
        delay(3 * POLL_MS)
        assertEquals(polls, clip.polls.size)
    }

    private companion object {
        const val POLL_MS = 50L
    }
}
