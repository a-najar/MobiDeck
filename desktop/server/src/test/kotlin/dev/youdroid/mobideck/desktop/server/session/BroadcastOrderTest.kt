package dev.youdroid.mobideck.desktop.server.session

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
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.live.LiveKeyService
import dev.youdroid.mobideck.desktop.server.live.PressOutcome
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.protocol.ServerMessage
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * Broadcasts (`showPage`, `strip`, `layout`, `features`) never reach a phone before its `welcome`
 * and initial state. The reference gets this from Node's single thread; here the strip / follow
 * watchers react to the phone being counted as connected on another thread, inside the handshake.
 */
class BroadcastOrderTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val pairing = PairingService(InMemoryDeviceStore(), FakeClock())
    private val clients = mutableListOf<TestWsClient>()
    private lateinit var sessions: DeckSessions
    private lateinit var server: DeckServer

    private fun profile(label: String): ProfileConfig = (parseConfigText(
        """{"name":"T","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"k","slot":0,"label":"$label","action":{"type":"text","text":"x"}}]},{"id":"apps","name":"Apps","keys":[]}]}""",
    ) as ConfigResult.Ok).config

    /** Broadcasts in the window between "authenticated" and "welcome queued", as the follow hub's replay can. */
    private val broadcastOnConnect = object : LiveKeyService {
        override fun setProfile(config: ProfileConfig) = Unit

        override fun hold(reason: String, active: Boolean) {
            if (!active) return
            sessions.sendToPhones(ServerMessage.ShowPage("apps"))
            sessions.setFeatures(DeckSessions.DEFAULT_FEATURES + "pointer")
            sessions.updateDeck(profile("Changed"))
        }

        override suspend fun pressToggle(key: ConfigKey) = PressOutcome.OK

        override fun close() = Unit
    }

    private suspend fun start() {
        sessions = DeckSessions(
            identity = ServerIdentity("b1d0c0de-0000-4000-8000-000000000001", "Test Mac"),
            pairing = pairing,
            config = profile("First"),
            execution = ActionExecution(FakeCommandBuilder(), RecordingActionRunner(), Platform.Mac),
            platform = Platform.Mac,
            handshakeTimeoutMs = 2_000,
            liveKeys = broadcastOnConnect,
        )
        var attempt = 0
        while (true) {
            val port = java.net.ServerSocket(0).use { it.localPort }
            server = DeckServer(ServerConfig(port = port, home = Files.createTempDirectory("mobideck-order"), host = "127.0.0.1"), sessions)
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
    }

    @Test
    fun `broadcasts sent while a phone is being authenticated arrive after its welcome and layout`() = runBlocking {
        start()
        val client = TestWsClient.connect(server.boundPort!!).also { clients += it }
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${pairing.code}"}""")
        assertEquals("welcome", client.next().type)
        val initialLayout = client.next()
        assertEquals("layout", initialLayout.type)
        assertEquals("showPage", client.next().type)
        assertEquals("features", client.next().type)
        assertEquals("layout", client.next().type, "the deck changed during the handshake: sent again, after the held ones")
    }
}
