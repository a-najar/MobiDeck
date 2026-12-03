package dev.youdroid.mobideck.desktop.server.keystate

import dev.youdroid.mobideck.desktop.server.DeckServer
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.fakes.ManualLiveTimer
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.live.LiveKeyService
import dev.youdroid.mobideck.desktop.server.live.PressOutcome
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.session.DeckSessions
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.protocol.WireKeyState
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

/**
 * The key-state and toggle cases of desktop-companion/src/server-v14.test.ts: a real WebSocket
 * server, the real hub (no coalescing delay) and a recording live-key service.
 */
class KeyStateSessionsTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val pairing = PairingService(InMemoryDeviceStore(), FakeClock())
    private val runner = RecordingActionRunner()
    private val timer = ManualLiveTimer()
    private val hub = CoalescingKeyStateHub(timer, timer::nowMillis, minIntervalMs = 0)
    private val clients = mutableListOf<TestWsClient>()
    private lateinit var sessions: DeckSessions
    private lateinit var server: DeckServer

    /** The reference test's stand-in: a press lights the key through the hub. */
    private val live = object : LiveKeyService {
        val toggles = CopyOnWriteArrayList<String>()
        val profiles = CopyOnWriteArrayList<ProfileConfig>()
        val holds = CopyOnWriteArrayList<Pair<String, Boolean>>()

        override fun setProfile(config: ProfileConfig) {
            profiles += config
        }

        override fun hold(reason: String, active: Boolean) {
            holds += reason to active
        }

        override suspend fun pressToggle(key: ConfigKey): PressOutcome {
            toggles += key.id
            hub.set(listOf(KeyStateUpdate(WireKeyState(key.id, on = true))))
            return PressOutcome.OK
        }

        override fun close() = Unit
    }

    private fun profile(extraKey: String = ""): ProfileConfig {
        val text = """
            {"name":"T","columns":4,"rows":2,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"plain","slot":0,"label":"Plain","action":{"type":"text","text":"x"}},
              {"id":"mute","slot":1,"label":"Mute","toggle":{"builtin":"micMute"}},
              {"id":"cpu","slot":2,"label":"CPU","live":{"source":"cpu"}}$extraKey
            ]}]}
        """.trimIndent()
        return (parseConfigText(text) as ConfigResult.Ok).config
    }

    private fun start() = runBlocking {
        sessions = DeckSessions(
            identity = ServerIdentity("b1d0c0de-0000-4000-8000-000000000001", "Test Mac"),
            pairing = pairing,
            config = profile(),
            execution = ActionExecution(FakeCommandBuilder(), runner, Platform.Mac),
            platform = Platform.Mac,
            handshakeTimeoutMs = 2_000,
            keyStates = hub,
            liveKeys = live,
        )
        var attempt = 0
        while (true) {
            server = DeckServer(ServerConfig(port = java.net.ServerSocket(0).use { it.localPort }, home = Files.createTempDirectory("mobideck-keystate"), host = "127.0.0.1"), sessions)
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
        hub.close()
    }

    /** Pairs a phone that lists [features]; returns it after welcome + layout. */
    private suspend fun connect(features: String = """["keyState"]"""): TestWsClient {
        val client = TestWsClient.connect(server.boundPort!!).also { clients += it }
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${pairing.code}","features":$features}""")
        assertEquals("welcome", client.next().type)
        assertEquals("layout", client.next().type)
        return client
    }

    /** The next message of [type] (pressResult answers can race with key-state pushes). */
    private suspend fun TestWsClient.nextOf(type: String): JsonObject {
        while (true) {
            val message = next()
            if (message.type == type) return message
        }
    }

    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `a toggle press goes to the live service and its state is pushed as keyState`() = runBlocking {
        start()
        val client = connect()
        client.send("""{"type":"press","keyId":"mute","requestId":"t1"}""")
        assertEquals(json("""{"type":"keyState","keys":[{"id":"mute","on":true}]}"""), client.nextOf("keyState"))
        assertTrue(client.nextOf("pressResult")["ok"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("mute"), live.toggles)
        assertEquals(0, runner.runs.size, "a toggle runs no key action itself")
    }

    @Test
    fun `a display-only live key answers ok without running anything`() = runBlocking {
        start()
        val client = connect()
        client.send("""{"type":"press","keyId":"cpu","requestId":"c1"}""")
        assertTrue(client.nextOf("pressResult")["ok"]!!.jsonPrimitive.boolean)
        assertEquals(0, runner.runs.size)
    }

    @Test
    fun `keyState goes only to clients that listed keyState, filtered to layout keys`() = runBlocking {
        start()
        val renders = connect()
        val old = connect("""["folders"]""")
        hub.set(listOf(KeyStateUpdate(WireKeyState("cpu", caption = "42%", value = 0.42)), KeyStateUpdate(WireKeyState("not-a-key", label = "x"))))
        assertEquals(json("""{"type":"keyState","keys":[{"id":"cpu","caption":"42%","value":0.42}]}"""), renders.nextOf("keyState"))
        old.send("""{"type":"press","keyId":"cpu","requestId":"o1"}""")
        assertEquals("pressResult", old.next().type, "a client without keyState must not get keyState")
    }

    @Test
    fun `a late joiner gets the current overrides as one replace keyState right after the layout`() = runBlocking {
        start()
        hub.set(listOf(KeyStateUpdate(WireKeyState("cpu", caption = "7%")), KeyStateUpdate(WireKeyState("gone", caption = "x"))))
        val client = connect()
        assertEquals(json("""{"type":"keyState","replace":true,"keys":[{"id":"cpu","caption":"7%"}]}"""), client.next())
    }

    @Test
    fun `a new layout is followed by a fresh replace snapshot of its keys`() = runBlocking {
        start()
        val client = connect()
        hub.set(listOf(KeyStateUpdate(WireKeyState("clock", label = "09:30"))))
        sessions.updateDeck(profile(""",{"id":"clock","slot":3,"label":"Clock","live":{"source":"clock"}}"""))
        assertEquals("layout", client.nextOf("layout").type)
        assertEquals(json("""{"type":"keyState","replace":true,"keys":[{"id":"clock","label":"09:30"}]}"""), client.next())
        assertEquals(2, live.profiles.size, "the service hears every profile (start, then the update)")
    }

    @Test
    fun `override images (now-playing artwork) are served by getImage`() = runBlocking {
        start()
        val client = connect()
        val png = byteArrayOf(1, 2, 3)
        val hash = "b".repeat(64)
        hub.set(listOf(KeyStateUpdate(WireKeyState("cpu", image = hash), png)))
        client.nextOf("keyState")
        client.send("""{"type":"getImage","hash":"$hash"}""")
        val image = client.nextOf("image")
        assertContentEquals(png, Base64.getDecoder().decode(image["data"]!!.jsonPrimitive.content))
    }

    @Test
    fun `the live service is held while a phone is connected`() = runBlocking {
        start()
        val client = connect()
        assertEquals(LiveKeyService.HOLD_PHONES to true, live.holds.last())
        client.close()
        val deadline = System.currentTimeMillis() + 5_000
        while (live.holds.last().second && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(20)
        assertEquals(LiveKeyService.HOLD_PHONES to false, live.holds.last())
    }
}
