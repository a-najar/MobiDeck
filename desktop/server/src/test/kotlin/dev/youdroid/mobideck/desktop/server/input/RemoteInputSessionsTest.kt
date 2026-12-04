package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.DeckServer
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingInputInjector
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.session.DeckSessions
import dev.youdroid.mobideck.desktop.server.session.ProtocolLimits
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.code
import dev.youdroid.mobideck.desktop.server.session.str
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.protocol.ServerFeatureNames
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

/**
 * The remote-input cases of desktop-companion/src/server-v14.test.ts, over a real WebSocket server:
 * the `pointer` / `keyboard` gate, the per-connection limits (pointer + scroll 120/s, click + typing
 * 30/s, excess dropped with one RATE_LIMITED per second), the release on close, and input queued
 * while remote input is switched off.
 */
class RemoteInputSessionsTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val clock = FakeClock()
    private val pairing = PairingService(InMemoryDeviceStore(), clock)
    private val input = RecordingInputInjector()
    private val clients = mutableListOf<TestWsClient>()
    private val home = Files.createTempDirectory("mobideck-remote-input")
    private lateinit var sessions: DeckSessions
    private lateinit var server: DeckServer

    private val profile = (
        parseConfigText("""{"name":"T","columns":1,"rows":1,"pages":[{"id":"main","name":"Main","keys":[]}]}""") as ConfigResult.Ok
        ).config

    private fun start(features: List<String> = DeckSessions.DEFAULT_FEATURES) = runBlocking {
        sessions = DeckSessions(
            identity = ServerIdentity("b1d0c0de-0000-4000-8000-000000000001", "Test Mac"),
            pairing = pairing,
            config = profile,
            execution = ActionExecution(FakeCommandBuilder(), RecordingActionRunner(), Platform.Mac),
            platform = Platform.Mac,
            clock = clock,
            remoteInput = input,
            features = features,
            handshakeTimeoutMs = 2_000,
        )
        var attempt = 0
        while (true) {
            server = DeckServer(ServerConfig(port = java.net.ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1"), sessions)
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
        home.toFile().deleteRecursively()
        Unit
    }

    private suspend fun connect() = TestWsClient.connect(server.boundPort!!).also { clients += it }

    private suspend fun pairedClient(): TestWsClient {
        val client = connect()
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${pairing.code}"}""")
        assertEquals("welcome", client.next().type)
        assertEquals("layout", client.next().type)
        return client
    }

    private suspend fun waitFor(condition: () -> Boolean) = withTimeout(TestWsClient.TIMEOUT_MS) { while (!condition()) delay(10) }

    private val all = listOf(ServerFeatureNames.GESTURES, ServerFeatureNames.POINTER, ServerFeatureNames.KEYBOARD)

    @Test
    fun `remote input is FEATURE_DISABLED until advertised, then reaches the injector in order`() = runBlocking {
        start()
        val client = pairedClient()
        client.send("""{"type":"pointer","dx":1,"dy":2}""")
        assertEquals("FEATURE_DISABLED", client.next().code)
        client.send("""{"type":"typeText","text":"hi"}""")
        assertEquals("FEATURE_DISABLED", client.next().code)
        assertEquals(emptyList(), input.events.toList())

        sessions.setFeatures(all)
        assertEquals(Json.parseToJsonElement("""{"type":"features","features":["gestures","pointer","keyboard"]}"""), client.next())
        client.send("""{"type":"pointer","dx":1,"dy":2}""")
        client.send("""{"type":"scroll","dx":0,"dy":-3}""")
        client.send("""{"type":"click","button":"right"}""")
        client.send("""{"type":"typeText","text":"hi"}""")
        client.send("""{"type":"typeKey","key":"a","modifiers":["cmd"]}""")
        waitFor { input.events.size >= 5 }
        assertEquals(listOf("pointer 1.0 2.0", "scroll 0.0 -3.0", "click right click", "typeText hi", "typeKey a cmd"), input.events.toList())
    }

    @Test
    fun `only pointer advertised - typing is FEATURE_DISABLED, the pointer works`() = runBlocking {
        start(listOf(ServerFeatureNames.GESTURES, ServerFeatureNames.POINTER))
        val client = pairedClient()
        client.send("""{"type":"typeKey","key":"enter"}""")
        assertTrue(client.next().str("message")!!.contains("\"keyboard\""))
        client.send("""{"type":"click","button":"left","state":"down"}""")
        waitFor { input.events.isNotEmpty() }
        assertEquals(listOf("click left down"), input.events.toList())
    }

    @Test
    fun `remote input over the rate limit is dropped with one RATE_LIMITED, and closing releases buttons`() = runBlocking {
        start(all)
        val client = pairedClient()
        repeat(40) { client.send("""{"type":"click","button":"left"}""") }
        assertEquals("RATE_LIMITED", client.next().code)
        waitFor { input.events.count { it.startsWith("click") } >= ProtocolLimits.MAX_INPUT_PER_SECOND }
        delay(100)
        assertEquals(ProtocolLimits.MAX_INPUT_PER_SECOND, input.events.count { it.startsWith("click") })
        client.close()
        waitFor { input.released > 0 }
    }

    @Test
    fun `motion has its own 120 per second budget, separate from clicks and typing`() = runBlocking {
        start(all)
        val client = pairedClient()
        repeat(ProtocolLimits.MAX_MOTION_PER_SECOND + 5) { client.send("""{"type":"pointer","dx":1,"dy":0}""") }
        assertEquals("RATE_LIMITED", client.next().code)
        client.send("""{"type":"typeText","text":"still"}""")
        waitFor { "typeText still" in input.events }
        assertEquals(ProtocolLimits.MAX_MOTION_PER_SECOND, input.events.count { it.startsWith("pointer") })
        clock.advance(1_001)
        client.send("""{"type":"scroll","dx":0,"dy":1}""")
        waitFor { "scroll 0.0 1.0" in input.events }
    }

    @Test
    fun `a connection that never used input does not release anything on close`() = runBlocking {
        start(all)
        val client = pairedClient()
        client.close()
        delay(200)
        assertEquals(0, input.released)
    }

    @Test
    fun `input queued when remote input is switched off is refused, not posted`() = runBlocking {
        start(all)
        val client = pairedClient()
        input.gate = kotlinx.coroutines.CompletableDeferred()
        client.send("""{"type":"click","button":"left","state":"down"}""")
        client.send("""{"type":"typeText","text":"late"}""")
        // Messages of one connection are handled in order: once this probe is answered, both inputs
        // passed the feature check and sit in the injection queue. Without it the typeText could still
        // be in flight when the features change, and be refused at arrival instead.
        client.send("""{"type":"getImage","hash":"${"0".repeat(64)}"}""")
        assertEquals("UNKNOWN_IMAGE", client.next().code)
        waitFor { input.started >= 1 }
        // The Settings switch: the injector first (as DesktopCompanion.applySettings), then the features.
        input.setEnabled(false)
        sessions.setFeatures(listOf(ServerFeatureNames.GESTURES))
        assertEquals("features", client.next().type)
        input.gate!!.complete(Unit)
        val refused = client.next()
        assertEquals("FEATURE_DISABLED" to REMOTE_INPUT_OFF, refused.code to refused.str("message"))
        assertEquals(emptyList(), input.events.toList())
        assertTrue(input.released > 0, "switching off released the held button")
    }
}
