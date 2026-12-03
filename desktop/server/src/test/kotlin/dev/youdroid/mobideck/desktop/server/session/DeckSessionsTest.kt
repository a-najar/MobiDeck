package dev.youdroid.mobideck.desktop.server.session

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.DeckServer
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.ExecutionResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingInputInjector
import dev.youdroid.mobideck.desktop.server.input.InputOutcome
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.protocol.ServerFeatureNames
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString

/** Ports server.test.ts: a real WebSocket server on an ephemeral port, fakes for every OS edge. */
class DeckSessionsTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val identity = ServerIdentity("b1d0c0de-0000-4000-8000-000000000001", "Test Mac")
    private val clock = FakeClock()
    private val pairing = PairingService(InMemoryDeviceStore(), clock)
    private val runner = RecordingActionRunner()
    private val input = RecordingInputInjector()
    private val paired = mutableListOf<ConnectedDevice>()
    private val failures = mutableListOf<KeyFailure>()
    private val clients = mutableListOf<TestWsClient>()
    private lateinit var sessions: DeckSessions
    private lateinit var server: DeckServer

    /** Like the reference: a missing platform side is "Not available on this computer". */
    private val builder = CommandBuilder { action, platform ->
        val side = if (action["type"] == null) action[if (platform == Platform.Mac) "mac" else "windows"] as? JsonObject else action
        if (side == null) BuildResult.Unavailable("Not available on this computer") else BuildResult.Ok(listOf(Command("run", listOf(side.toString()))))
    }

    private fun profile(label: String = "Hello"): ProfileConfig {
        val text = """
            {"name":"Test","columns":2,"rows":2,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"say-hi","slot":0,"label":"$label","action":{"type":"text","text":"hi"},"holdAction":{"type":"text","text":"held"}},
              {"id":"win-only","slot":1,"label":"Win","action":{"windows":{"type":"openApp","app":"notepad"}}}
            ]}]}
        """.trimIndent()
        return (parseConfigText(text) as ConfigResult.Ok).config
    }

    private val png = ByteArray(64) { 0x7f }
    private val hash = png.toByteString().sha256().hex()
    private fun images() = ProfileImages(mapOf("say-hi" to hash), mapOf(hash to png))

    private fun start(
        runner: ActionRunner = this.runner,
        features: List<String> = DeckSessions.DEFAULT_FEATURES,
        images: ProfileImages = ProfileImages.NONE,
        clock: Clock = this.clock,
    ) = runBlocking {
        sessions = DeckSessions(
            identity = identity,
            pairing = pairing,
            config = profile(),
            execution = ActionExecution(builder, runner, Platform.Mac),
            platform = Platform.Mac,
            clock = clock,
            events = object : SessionEvents {
                override fun devicePaired(device: ConnectedDevice) {
                    paired += device
                }

                override fun keyFailed(failure: KeyFailure) {
                    failures += failure
                }
            },
            images = images,
            remoteInput = input,
            features = features,
            handshakeTimeoutMs = 300,
        )
        // A free port can be taken by a parallel test between the probe and the bind: try again.
        var attempt = 0
        while (true) {
            server = DeckServer(ServerConfig(port = freePort(), home = Files.createTempDirectory("mobideck-sessions"), host = "127.0.0.1"), sessions)
            try {
                server.start()
                break
            } catch (e: java.net.BindException) {
                if (++attempt == BIND_ATTEMPTS) throw e
            }
        }
    }

    private fun freePort() = java.net.ServerSocket(0).use { it.localPort }

    private companion object {
        const val BIND_ATTEMPTS = 5
    }

    @AfterTest
    fun tearDown() = runBlocking {
        clients.forEach { it.close() }
        if (::server.isInitialized) server.stop()
    }

    private suspend fun connect() = TestWsClient.connect(server.boundPort!!).also { clients += it }

    private fun pairJson(code: String = pairing.code, features: String = "") =
        """{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"$code"$features}"""

    private suspend fun pairNewClient(features: String = ""): Pair<TestWsClient, String> {
        val client = connect()
        client.send(pairJson(features = features))
        val welcome = client.next()
        assertEquals("welcome", welcome.type)
        assertEquals("layout", client.next().type)
        return client to welcome.str("token")!!
    }

    @Test
    fun `pairs with the code, sends welcome + layout, and runs a pressed key`() = runBlocking {
        start()
        val client = connect()
        val codeBefore = pairing.code
        client.send(pairJson())
        val welcome = client.next()
        assertEquals("welcome", welcome.type)
        assertEquals(1, welcome["v"]!!.jsonPrimitive.content.toInt())
        assertEquals(identity.serverId, welcome.str("serverId"))
        assertEquals("Test Mac", welcome.str("serverName"))
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(welcome.str("token")!!))
        assertEquals(JsonArray(listOf(JsonPrimitive("gestures"))), welcome["features"])
        assertNotEquals(codeBefore, pairing.code, "code rotates after a successful pairing")
        assertEquals(listOf(ConnectedDevice(device, "Pixel 9")), paired)

        val layout = client.next()
        assertEquals("layout", layout.type)
        assertEquals("Hello", layout["profile"]!!.jsonObject["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray[0].jsonObject.str("label"))
        assertFalse(layout.toString().contains("action"), "actions never go on the wire")

        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-1"}""")
        assertEquals(Json.parseToJsonElement("""{"type":"pressResult","requestId":"r-1","keyId":"say-hi","ok":true}"""), client.next())
        assertEquals(listOf(listOf(Command("run", listOf("""{"type":"text","text":"hi"}""")))), runner.runs)
        assertEquals(listOf(ConnectedDevice(device, "Pixel 9")), sessions.connectedDevices.value)
    }

    @Test
    fun `resumes with hello + token, welcome carries no token`() = runBlocking {
        start()
        val (first, token) = pairNewClient()
        first.close()
        val client = connect()
        client.send("""{"type":"hello","v":1,"deviceId":"$device","deviceName":"Pixel 9","token":"$token"}""")
        val welcome = client.next()
        assertEquals("welcome", welcome.type)
        assertFalse("token" in welcome)
        assertEquals("layout", client.next().type)
    }

    @Test
    fun `rejects hello with a bad token - PAIRING_REQUIRED + close 4003`() = runBlocking {
        start()
        val client = connect()
        client.send("""{"type":"hello","v":1,"deviceId":"$device","deviceName":"Pixel 9","token":"bm90LWEtcmVhbC10b2tlbg"}""")
        assertEquals("PAIRING_REQUIRED", client.next().code)
        assertEquals(4003, client.closedCode())
    }

    @Test
    fun `closes 4001 on press, getImage or a binary frame before authentication`() = runBlocking {
        start()
        for (message in listOf("""{"type":"press","keyId":"say-hi","requestId":"r-1"}""", """{"type":"getImage","hash":"${"a".repeat(64)}"}""", """{"type":"peers","peers":[]}""")) {
            val client = connect()
            client.send(message)
            assertEquals("NOT_AUTHENTICATED", client.next().code, message)
            assertEquals(4001, client.closedCode())
        }
        assertTrue(runner.runs.isEmpty())
    }

    @Test
    fun `closes 4001 on garbage before authentication`() = runBlocking {
        start()
        val client = connect()
        client.send("not json")
        assertEquals("BAD_MESSAGE", client.next().code)
        assertEquals(4001, client.closedCode())
    }

    @Test
    fun `closes 4002 on an unsupported version`() = runBlocking {
        start()
        val client = connect()
        client.send("""{"type":"hello","v":2,"deviceId":"$device","deviceName":"x","token":"abc"}""")
        assertEquals("UNSUPPORTED_VERSION", client.next().code)
        assertEquals(4002, client.closedCode())
    }

    @Test
    fun `closes 4001 when no handshake arrives in time`() = runBlocking {
        start()
        val client = connect()
        assertEquals("NOT_AUTHENTICATED", client.next().code)
        assertEquals(4001, client.closedCode())
    }

    @Test
    fun `wrong code - BAD_CODE 4004 four times, then TOO_MANY_ATTEMPTS 4005 and the code rotates`() = runBlocking {
        start()
        val code = pairing.code
        val wrong = if (code == "000000") "111111" else "000000"
        repeat(4) {
            val client = connect()
            client.send(pairJson(code = wrong))
            assertEquals("BAD_CODE", client.next().code)
            assertEquals(4004, client.closedCode())
            assertEquals(code, pairing.code)
        }
        val client = connect()
        client.send(pairJson(code = wrong))
        assertEquals("TOO_MANY_ATTEMPTS", client.next().code)
        assertEquals(4005, client.closedCode())
        assertNotEquals(code, pairing.code)
    }

    @Test
    fun `a second burnt code pauses pairing for every connection - TOO_MANY_ATTEMPTS 4005 even with the right code (D1)`() = runBlocking {
        start()
        suspend fun attempt(code: String): Pair<String?, Int?> {
            val client = connect()
            client.send(pairJson(code = code))
            return client.next().code to client.closedCode()
        }
        repeat(2) {
            val wrong = if (pairing.code == "000000") "111111" else "000000"
            repeat(4) { assertEquals("BAD_CODE" to 4004, attempt(wrong)) }
            assertEquals("TOO_MANY_ATTEMPTS" to 4005, attempt(wrong))
        }
        val code = pairing.code
        assertEquals("TOO_MANY_ATTEMPTS" to 4005, attempt(code))
        assertEquals(code, pairing.code, "a refused attempt does not rotate the code")
        clock.now += pairing.pausedForMillis
        val client = connect()
        client.send(pairJson(code = code))
        assertEquals("welcome", client.next().type)
    }

    @Test
    fun `answers unknown keys with UNKNOWN_KEY + pressResult ok false and stays open`() = runBlocking {
        start()
        val (client) = pairNewClient()
        client.send("""{"type":"press","keyId":"ghost","requestId":"r-9"}""")
        assertEquals("UNKNOWN_KEY", client.next().code)
        val result = client.next()
        assertEquals("pressResult", result.type)
        assertEquals(false, result["ok"]!!.jsonPrimitive.boolean)
        assertEquals("r-9", result.str("requestId"))
        // Still open: an unknown type is BAD_MESSAGE without closing once authenticated.
        client.send("""{"type":"mystery"}""")
        assertEquals("BAD_MESSAGE", client.next().code)
        client.send("""{"type":"hello","v":1,"deviceId":"$device","deviceName":"x","token":"abc"}""")
        assertEquals("BAD_MESSAGE", client.next().code, "already authenticated")
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-10"}""")
        assertEquals(true, client.next()["ok"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `reports a missing platform variant as not available`() = runBlocking {
        start()
        val (client) = pairNewClient()
        client.send("""{"type":"press","keyId":"win-only","requestId":"r-2"}""")
        assertEquals(
            Json.parseToJsonElement("""{"type":"pressResult","requestId":"r-2","keyId":"win-only","ok":false,"message":"Not available on this computer"}"""),
            client.next(),
        )
        assertTrue(runner.runs.isEmpty())
        assertTrue(failures.isEmpty(), "an unavailable action is not a key failure")
    }

    @Test
    fun `gestures - hold runs the hold action, needs the gestures feature`() = runBlocking {
        start()
        val (client) = pairNewClient()
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-1","gesture":"hold"}""")
        assertEquals(true, client.next()["ok"]!!.jsonPrimitive.boolean)
        assertEquals(listOf(Command("run", listOf("""{"type":"text","text":"held"}"""))), runner.runs.single())
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-2","gesture":"double"}""")
        assertEquals("This key has no double-tap action", client.next().str("message"))

        sessions.setFeatures(emptyList())
        assertEquals(Json.parseToJsonElement("""{"type":"features","features":[]}"""), client.next())
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-3","gesture":"hold"}""")
        assertEquals("FEATURE_DISABLED", client.next().code)
    }

    @Test
    fun `rate-limits more than 20 presses per second`() = runBlocking {
        start()
        val (client) = pairNewClient()
        repeat(25) { client.send("""{"type":"press","keyId":"say-hi","requestId":"r-$it"}""") }
        // 25 pressResults plus one RATE_LIMITED error per rejected press.
        val messages = (0 until 30).map { client.next() }
        assertEquals(5, messages.count { it.code == "RATE_LIMITED" })
        assertEquals(20, messages.count { it.type == "pressResult" && it["ok"]!!.jsonPrimitive.boolean })
        assertEquals(20, runner.runs.size)
        // The window slides: a second later presses are accepted again.
        clock.advance(1_000)
        client.send("""{"type":"press","keyId":"say-hi","requestId":"later"}""")
        assertEquals(true, client.next()["ok"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `broadcasts a new layout when the config changes, not when it is the same`() = runBlocking {
        start()
        val (client) = pairNewClient()
        sessions.updateDeck(profile()) // identical: nothing sent
        sessions.updateDeck(profile("Renamed"))
        val layout = client.next()
        assertEquals("layout", layout.type)
        assertEquals("Renamed", layout["profile"]!!.jsonObject["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray[0].jsonObject.str("label"))
    }

    @Test
    fun `closes 1009 on frames over 64 KiB`() = runBlocking {
        start()
        val (client) = pairNewClient()
        client.send("""{"type":"press","keyId":"say-hi","requestId":"${"x".repeat(70 * 1024)}"}""")
        assertEquals(1009, client.closedCode())
    }

    @Test
    fun `disconnects a revoked device on its next press (4003)`() = runBlocking {
        start()
        val (client) = pairNewClient()
        pairing.revoke(device)
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-1"}""")
        assertEquals("PAIRING_REQUIRED", client.next().code)
        assertEquals(4003, client.closedCode())
        assertTrue(runner.runs.isEmpty())
    }

    @Test
    fun `disconnectDevice closes the phone with PAIRING_REQUIRED (4003)`() = runBlocking {
        start()
        val (client) = pairNewClient()
        sessions.disconnectDevice(device)
        assertEquals("PAIRING_REQUIRED", client.next().code)
        assertEquals(4003, client.closedCode())
        assertEquals(emptyList(), sessions.connectedDevices.value)
    }

    @Test
    fun `reports connection counts and key failures`() = runBlocking {
        start(runner = RecordingActionRunner(ExecutionResult(ok = false, message = "blocked", accessibilityBlocked = true)))
        val (client) = pairNewClient()
        assertEquals(1, sessions.connectedDevices.value.size)
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-1"}""")
        val result = client.next()
        assertEquals(false, result["ok"]!!.jsonPrimitive.boolean)
        assertEquals("blocked", result.str("message"))
        assertEquals(listOf(KeyFailure("say-hi", "blocked", accessibilityBlocked = true)), failures)
        client.close()
        withTimeout(TestWsClient.TIMEOUT_MS) { while (sessions.connectedDevices.value.isNotEmpty()) delay(10) }
    }

    @Test
    fun `a runner that throws answers Action failed`() = runBlocking {
        start(runner = object : ActionRunner {
            override suspend fun run(commands: List<Command>): ExecutionResult = error("boom")
        })
        val (client) = pairNewClient()
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-1"}""")
        assertEquals("Action failed", client.next().str("message"))
        assertEquals(listOf(KeyFailure("say-hi", "Action failed", false)), failures)
    }

    @Test
    fun `pressResult messages are clamped to 200 chars`() = runBlocking {
        start(runner = RecordingActionRunner(ExecutionResult(ok = false, message = "x".repeat(500))))
        val (client) = pairNewClient()
        client.send("""{"type":"press","keyId":"say-hi","requestId":"r-1"}""")
        assertEquals(200, client.next().str("message")!!.length)
    }

    // ---- key images (v1.1) ----

    @Test
    fun `puts the image hash on the key and serves getImage after auth`() = runBlocking {
        start(images = images())
        val client = connect()
        client.send(pairJson())
        client.next()
        val keys = client.next()["profile"]!!.jsonObject["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray
        assertEquals(hash, keys[0].jsonObject.str("image"))
        assertFalse("image" in keys[1].jsonObject)

        client.send("""{"type":"getImage","hash":"$hash"}""")
        val image = client.next()
        assertEquals("image", image.type)
        assertEquals("image/png", image.str("mime"))
        val bytes = Base64.getDecoder().decode(image.str("data"))
        assertEquals(hash, bytes.toByteString().sha256().hex())

        client.send("""{"type":"getImage","hash":"${"a".repeat(64)}"}""")
        assertEquals("UNKNOWN_IMAGE", client.next().code)
        client.send("""{"type":"getImage","hash":"NOT-A-HASH"}""")
        assertEquals("BAD_MESSAGE", client.next().code)
    }

    @Test
    fun `only serves images of the current profile, re-sends the layout when images change`() = runBlocking {
        start(images = images())
        val (client) = pairNewClient()
        sessions.updateDeck(profile(), images()) // identical: no new layout
        sessions.updateDeck(profile()) // images gone
        val layout = client.next()
        assertFalse("image" in layout["profile"]!!.jsonObject["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray[0].jsonObject)
        client.send("""{"type":"getImage","hash":"$hash"}""")
        assertEquals("UNKNOWN_IMAGE", client.next().code)
    }

    @Test
    fun `rate-limits more than 64 getImage per second and stays open`() = runBlocking {
        start(images = images())
        val (client) = pairNewClient()
        repeat(70) { client.send("""{"type":"getImage","hash":"$hash"}""") }
        val messages = (0 until 70).map { client.next() }
        assertEquals(64, messages.count { it.type == "image" })
        assertEquals(6, messages.count { it.code == "RATE_LIMITED" })
    }

    // ---- v1.4 messages without their services ----

    @Test
    fun `messages whose feature is not advertised are FEATURE_DISABLED, slides UNKNOWN_KEY`() = runBlocking {
        start()
        val (client) = pairNewClient()
        for (message in listOf("""{"type":"pointer","dx":1,"dy":2}""", """{"type":"selectProfile","id":"x"}""", """{"type":"cameraStatus","streaming":true,"facing":"back"}""", """{"type":"peers","peers":[]}""")) {
            client.send(message)
            assertEquals("FEATURE_DISABLED", client.next().code, message)
        }
        client.send("""{"type":"slide","id":"strip:volume","value":0.5}""")
        assertEquals("UNKNOWN_KEY", client.next().code)
        client.send("""{"type":"press","keyId":"strip:esc","requestId":"r"}""")
        assertTrue(client.next().str("message")!!.contains("strip"))
        assertTrue(client.next().type == "pressResult")
        assertTrue(input.events.isEmpty())
    }

    @Test
    fun `remote input reaches the injector while advertised and is released on close`() = runBlocking {
        start(features = listOf(ServerFeatureNames.GESTURES, ServerFeatureNames.POINTER, ServerFeatureNames.KEYBOARD))
        val (client) = pairNewClient()
        client.send("""{"type":"pointer","dx":5000,"dy":-2}""")
        client.send("""{"type":"click","button":"left","state":"down"}""")
        client.send("""{"type":"typeKey","key":"a","modifiers":["cmd","shift"]}""")
        client.send("""{"type":"typeText","text":"hi"}""")
        withTimeout(TestWsClient.TIMEOUT_MS) { while (input.events.size < 4) delay(10) }
        assertEquals(listOf("pointer 1000.0 -2.0", "click left down", "typeKey a cmd+shift", "typeText hi"), input.events)

        input.outcome = InputOutcome(ok = false, message = "Accessibility is off")
        client.send("""{"type":"scroll","dx":0,"dy":3}""")
        assertEquals("Accessibility is off", client.next().str("message"))

        client.close()
        withTimeout(TestWsClient.TIMEOUT_MS) { while (input.released == 0) delay(10) }
    }

    @Test
    fun `closeAll shuts every connection with 1001`() = runBlocking {
        start()
        val (client) = pairNewClient()
        sessions.closeAll()
        assertNotNull(client.closedCode()).also { assertEquals(1001, it) }
        assertEquals(emptyList(), sessions.connectedDevices.value)
    }

    @Test
    fun `remote input past the pending limit is answered busy, not queued without bound`() = runBlocking {
        // Every reading of the clock is 10 ms later: the 120/s motion limit never trips.
        val ticking = object : Clock {
            private val now = java.util.concurrent.atomic.AtomicLong(0)
            override fun nowMillis() = now.addAndGet(10)
        }
        start(features = listOf(ServerFeatureNames.GESTURES, ServerFeatureNames.POINTER), clock = ticking)
        val (client) = pairNewClient()
        input.gate = CompletableDeferred()
        repeat(DeckSessions.MAX_PENDING_INPUT + 8) {
            client.send("""{"type":"pointer","dx":1,"dy":1}""")
        }
        val error = client.next()
        assertEquals("FEATURE_DISABLED" to DeckSessions.INPUT_BUSY, error.code to error.str("message"))
        input.gate!!.complete(Unit)
        Unit
    }

    @Test
    fun `input still queued when the phone disconnects is dropped, then buttons are released`() = runBlocking {
        start(features = listOf(ServerFeatureNames.GESTURES, ServerFeatureNames.POINTER, ServerFeatureNames.KEYBOARD))
        val (client) = pairNewClient()
        input.gate = CompletableDeferred()
        client.send("""{"type":"click","button":"left","state":"down"}""")
        client.send("""{"type":"typeText","text":"one"}""")
        client.send("""{"type":"typeText","text":"two"}""")
        withTimeout(TestWsClient.TIMEOUT_MS) { while (input.started == 0) delay(10) }
        client.close()
        withTimeout(TestWsClient.TIMEOUT_MS) { while (input.released == 0) delay(10) }
        input.gate!!.complete(Unit)
        delay(200)
        assertEquals(emptyList(), input.events.toList(), "nothing is injected for a phone that went away")
    }

    @Test
    fun `a peer that ignores our close frame is still disconnected`() = runBlocking {
        // Unlike `ws`, Ktor CIO drops the TCP connection as soon as our close frame is sent, so a
        // client that never answers it cannot hold the socket open. This guards that behaviour.
        start()
        java.net.Socket("127.0.0.1", server.boundPort!!).use { socket ->
            socket.soTimeout = TestWsClient.TIMEOUT_MS.toInt()
            val out = socket.getOutputStream()
            out.write(
                ("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(),
            )
            // A wrong code: the server answers BAD_CODE and closes 4004. This client never answers the close.
            val payload = pairJson(code = "abc").toByteArray()
            out.write(byteArrayOf(0x81.toByte(), (0x80 or payload.size).toByte(), 0, 0, 0, 0) + payload)
            out.flush()
            val started = System.nanoTime()
            val inbound = socket.getInputStream()
            while (inbound.read() != -1) Unit // until the server drops the TCP connection
            val waitedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(waitedMs < TestWsClient.TIMEOUT_MS, "server dropped the socket after $waitedMs ms")
        }
        withTimeout(TestWsClient.TIMEOUT_MS) { while (sessions.connectedDevices.value.isNotEmpty()) delay(10) }
    }
}
