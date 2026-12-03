package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.FakeLiveReaders
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.type
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The companion end to end with fake readers: a phone that renders keyState sees the deck's live
 * keys, a toggle press runs its action through the companion's builder and runner, and nothing is
 * read while no phone is connected.
 */
class CompanionLiveKeysTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val root = Files.createTempDirectory("mobideck-live-")
    private val home = root.resolve("home")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runner = RecordingActionRunner()
    private val readers = FakeLiveReaders()
    private lateinit var companion: DesktopCompanion

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        if (::companion.isInitialized) companion.stop()
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private fun start(): Int = runBlocking {
        Files.createDirectories(home)
        Files.writeString(
            home.resolve("profile.json"),
            """
            {"name":"Live","columns":3,"rows":1,"pages":[{"id":"main","name":"Main","keys":[
              {"id":"bat","slot":0,"label":"Battery","live":{"source":"battery"}},
              {"id":"focus","slot":1,"label":"Focus","toggle":{"on":{"type":"text","text":"on"},"off":{"type":"text","text":"off"},"onLabel":"In focus"}},
              {"id":"mail","slot":2,"label":"Mail","live":{"source":"unreadMail"}}
            ]}]}
            """.trimIndent(),
        )
        readers.unreadMail = 3
        companion = DesktopCompanion(
            config = ServerConfig(port = ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1"),
            edges = CompanionEdges(FakeCommandBuilder(), runner, FakeDiscovery(), platform = Platform.Mac, liveSources = readers.sources()),
            scope = scope,
            handshakeTimeoutMs = 2_000,
        )
        companion.start()
        assertIs<ServerStatus.Running>(companion.status.value).port
    }

    private suspend fun TestWsClient.nextOf(type: String): JsonObject {
        while (true) {
            val message = next()
            if (message.type == type) return message
        }
    }

    @Test
    fun `a phone sees live keys update and flips a custom toggle`(): Unit = runBlocking {
        val port = start()
        assertEquals(0, readers.readsOf("battery"), "nothing is read while no phone is connected")

        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}","features":["keyState"]}""")
        assertEquals("welcome", client.next().type)
        val seen = mutableMapOf<String, JsonObject>()
        withTimeout(5_000) {
            while (seen.keys != setOf("bat", "focus", "mail")) {
                client.nextOf("keyState")["keys"]!!.let { keys -> (keys as kotlinx.serialization.json.JsonArray).forEach { k -> (k as JsonObject).let { seen[it["id"]!!.jsonPrimitive.content] = it } } }
            }
        }
        assertEquals<JsonElement?>(Json.parseToJsonElement("""{"id":"bat","caption":"80%","value":0.8,"icon":"battery"}"""), seen["bat"])
        assertEquals<JsonElement?>(Json.parseToJsonElement("""{"id":"mail","caption":"3 unread","badge":3}"""), seen["mail"])
        assertEquals<JsonElement?>(Json.parseToJsonElement("""{"id":"focus","on":false}"""), seen["focus"])

        client.send("""{"type":"press","keyId":"focus","requestId":"f1"}""")
        // The hub sends at most 10 keyState messages a second, so the lit key may come after the answer.
        var answered = false
        var lit: JsonElement? = null
        withTimeout(5_000) {
            while (!answered || lit == null) {
                val message = client.next()
                when (message.type) {
                    "pressResult" -> answered = message["ok"]!!.jsonPrimitive.boolean
                    "keyState" -> message["keys"]!!.jsonArray.firstOrNull { it.jsonObject["id"]!!.jsonPrimitive.content == "focus" }?.let { lit = it }
                }
            }
        }
        assertEquals<JsonElement?>(Json.parseToJsonElement("""{"id":"focus","on":true,"label":"In focus"}"""), lit)
        assertEquals(listOf("\"text\""), runner.runs.single().single().args, "the toggle's on action ran through the companion's runner: ${runner.runs}")

        client.close()
        val readsWhenGone = withTimeout(5_000) {
            while (companion.pairedDevices.value.any { it.connected }) delay(10)
            readers.readsOf("battery")
        }
        delay(300)
        assertEquals(readsWhenGone, readers.readsOf("battery"), "readers stop with the last phone")
    }
}
