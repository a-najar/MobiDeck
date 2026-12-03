package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.DeckServer
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.TempDownloadsFolder
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.session.DeckSessions
import dev.youdroid.mobideck.desktop.server.session.str
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.protocol.ServerFeatureNames
import dev.youdroid.mobideck.protocol.relay.Mdx1
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * Ports desktop-companion/src/server-relay.test.ts: v1.6 in the WebSocket server, feature negotiation
 * (both sides), binary dispatch (MDX1 → transfers, anything else dropped) and frame limits. Ephemeral
 * ports, temp folders, a fake clipboard: nothing touches ~/Downloads or the real clipboard.
 */
class RelayServerTest {
    private val phone = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val self = ServerIdentity("b1d0c0de-0000-4000-8000-000000000001", "Test Mac")
    private val peerId = "b1d0c0de-0000-4000-8000-000000000002"
    private val peersJson = """{"type":"peers","peers":[{"id":"$peerId","name":"Other PC"}]}"""
    private val xfer = "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b"
    private val pairing = PairingService(InMemoryDeviceStore())
    private val clipboard = FakeClipboard()
    private val dir: Path = Files.createTempDirectory("mobideck-srv-relay-")
    private val clients = mutableListOf<RelayWsClient>()
    private var relay: RelayEndpoint? = null
    private lateinit var server: DeckServer

    private val builder = CommandBuilder { action, _ -> BuildResult.Ok(listOf(Command("run", listOf(action.toString())))) }

    private val profile = (
        parseConfigText(
            """
            {"name":"Relay","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"clip","slot":0,"label":"Clip","action":{"type":"sendClipboard","to":"other"}},
              {"id":"files","slot":1,"label":"Files","action":{"type":"sendFiles","to":"other"}}
            ]}]}
            """.trimIndent(),
        ) as ConfigResult.Ok
        ).config

    private suspend fun start(withRelay: Boolean = true) {
        val endpoint = if (withRelay) {
            RelayEndpoint(Platform.Mac, InMemorySettingsStore(), TempDownloadsFolder(dir.resolve("dl")), clipboard).also { it.open(self.serverId) }
        } else {
            null
        }
        relay = endpoint
        val features = DeckSessions.DEFAULT_FEATURES + if (withRelay) listOf(ServerFeatureNames.RELAY) else emptyList()
        val sessions = DeckSessions(
            identity = self,
            pairing = pairing,
            config = profile,
            execution = ActionExecution(builder, RecordingActionRunner(), Platform.Mac),
            platform = Platform.Mac,
            features = features,
            relay = endpoint ?: NoRelaySessions,
        )
        var attempt = 0
        while (true) {
            server = DeckServer(ServerConfig(port = java.net.ServerSocket(0).use { it.localPort }, home = dir, host = "127.0.0.1"), sessions)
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
        relay?.close()
        dir.toFile().deleteRecursively()
        Unit
    }

    private suspend fun connect(features: String): Pair<RelayWsClient, kotlinx.serialization.json.JsonObject> {
        val client = RelayWsClient.connect(server.boundPort!!).also { clients += it }
        client.send("""{"type":"pair","v":1,"deviceId":"$phone","deviceName":"Pixel","code":"${pairing.code}","features":$features}""")
        val welcome = client.next()
        assertEquals("welcome", welcome.type)
        assertEquals("layout", client.next().type)
        return client to welcome
    }

    private fun relay(): RelayEndpoint = relay!!

    @Test
    fun `advertises relay - a phone with relay becomes a route (peers and key presses)`() = runBlocking {
        start()
        val (client, welcome) = connect("""["relay"]""")
        assertEquals(JsonArray(listOf(JsonPrimitive("gestures"), JsonPrimitive("relay"))), welcome["features"])
        client.send(peersJson)
        until(2_000, "peers") { relay().peers.value.size == 1 }
        clipboard.copy("hello")
        client.send("""{"type":"press","keyId":"clip","requestId":"r1"}""")
        val offer = client.next()
        assertEquals("xferOffer", offer.type)
        assertEquals(peerId, offer.str("to"))
        assertEquals("clipboard", offer.str("purpose"))
        assertEquals(
            Json.parseToJsonElement("""{"type":"pressResult","requestId":"r1","keyId":"clip","ok":true,"message":"Sending the clipboard to Other PC"}"""),
            client.next(),
        )
        // No picker here (headless): sendFiles keys say so.
        client.send("""{"type":"press","keyId":"files","requestId":"r2"}""")
        val files = client.next()
        assertEquals("false", files["ok"].toString())
        assertTrue("needs the MobiDeck app" in files.str("message")!!)
        // The phone goes away: its peers are forgotten.
        client.close()
        until(2_000, "peers forgotten") { relay().peers.value.isEmpty() }
    }

    @Test
    fun `a phone without relay in its features gets FEATURE_DISABLED for relay messages`() = runBlocking {
        start()
        val (client) = connect("[]")
        client.send(peersJson)
        val error = client.next()
        assertEquals("FEATURE_DISABLED", error.str("code"))
        assertTrue("relay" in error.str("message")!!)
        assertEquals(emptyList(), relay().peers.value)
        client.send("""{"type":"press","keyId":"clip","requestId":"r"}""")
        val result = client.next()
        assertEquals("false", result["ok"].toString())
        assertTrue("No other computer" in result.str("message")!!)
    }

    @Test
    fun `malformed relay messages are BAD_MESSAGE and the connection stays open`() = runBlocking {
        start()
        val (client) = connect("""["relay"]""")
        client.send("""{"type":"xferProgress","id":"$xfer","received":-5}""")
        assertEquals("BAD_MESSAGE", client.next().str("code"))
        client.send(peersJson)
        until { relay().peers.value.size == 1 }
    }

    @Test
    fun `binary - MDX1 for no active transfer and other frames are dropped silently - a full chunk fits`() = runBlocking {
        start()
        val (client) = connect("""["relay"]""")
        client.sendBinary(Mdx1.encode(xfer, 0, 0, ByteArray(256 * 1024) { 1 }))
        client.sendBinary("garbage frame".encodeToByteArray())
        client.sendBinary(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())) // a JPEG, but no camera here
        assertTrue(client.quiet())
        // Text frames are still held to 64 KiB.
        client.send("""{"type":"peers","peers":[{"id":"$peerId","name":"${"x".repeat(70 * 1024)}"}]}""")
        assertEquals(1009, client.closedCode())
    }

    @Test
    fun `a binary frame over 256 KiB plus 32 closes 1009`() = runBlocking {
        start()
        val (client) = connect("""["relay"]""")
        client.sendBinary(Mdx1.encode(xfer, 0, 0, ByteArray(256 * 1024) { 1 }) + byteArrayOf(0))
        assertEquals(1009, client.closedCode())
    }

    @Test
    fun `a phone that receives - MDX1 frames go to the transfer which completes`() = runBlocking {
        start()
        val (client) = connect("""["relay"]""")
        client.send("""{"type":"xferOffer","id":"$xfer","from":{"id":"$peerId","name":"Other PC"},"purpose":"files","files":[{"path":"hi.txt","size":2}],"total":2}""")
        assertEquals(Json.parseToJsonElement("""{"type":"xferAccept","id":"$xfer","resume":[{"index":0,"offset":0}]}"""), client.next())
        client.sendBinary(Mdx1.encode(xfer, 0, 0, "hi".encodeToByteArray()))
        assertEquals(Json.parseToJsonElement("""{"type":"xferProgress","id":"$xfer","received":2}"""), client.next())
        client.send("""{"type":"xferEnd","id":"$xfer","sha256":["8f434346648f6b96df89dda901c5176b10a6d83961dd3c1ac88b59b2dc327aa4"]}""")
        assertEquals(Json.parseToJsonElement("""{"type":"xferDone","id":"$xfer","ok":true,"saved":"hi.txt"}"""), client.next())
        assertEquals("hi", Files.readString(dir.resolve("dl/hi.txt")))
    }

    @Test
    fun `without relay - not advertised and 64 KiB for every frame`() = runBlocking {
        start(withRelay = false)
        val (client, welcome) = connect("""["relay"]""")
        assertEquals(JsonArray(listOf(JsonPrimitive("gestures"))), welcome["features"])
        client.send("""{"type":"peers","peers":[]}""")
        assertEquals("FEATURE_DISABLED", client.next().str("code"))
        client.send("""{"type":"press","keyId":"clip","requestId":"r"}""")
        val result = client.next()
        assertEquals(RelaySessions.NOT_AVAILABLE, result.str("message"))
        client.sendBinary(ByteArray(65 * 1024))
        assertEquals(1009, client.closedCode())
    }
}
