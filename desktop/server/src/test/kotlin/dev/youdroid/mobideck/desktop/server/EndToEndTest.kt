package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.data.remote.KtorDeckSocketFactory
import dev.youdroid.mobideck.data.remote.WebSocketDeckRemote
import dev.youdroid.mobideck.data.remote.deckHttpClient
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.PairingProblem
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PressResult
import io.ktor.client.engine.okhttp.OkHttp
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * The phone's own client (`:shared:core` WebSocketDeckRemote over KtorDeckSocketFactory, as on iOS
 * and desktop) against the Kotlin companion on a free port: pair, press, reconnect with the token,
 * revoke. Only the OS edges are fakes (dry-run runner, fake mDNS); stores are the real files in a
 * temp MOBIDECK_HOME.
 */
class EndToEndTest {
    private val home = Files.createTempDirectory("mobideck-e2e-")
    private val companionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val phoneThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val phoneScope = CoroutineScope(SupervisorJob() + phoneThread)
    private val http = deckHttpClient(OkHttp)
    private val runner = RecordingActionRunner()
    private val builder = FakeCommandBuilder()
    private val port = ServerSocket(0).use { it.localPort }
    private val companion = DesktopCompanion(
        config = ServerConfig(port = port, home = home, host = "127.0.0.1"),
        edges = CompanionEdges(builder, runner, FakeDiscovery(), platform = Platform.Mac),
        scope = companionScope,
        reloadIntervalMs = 100,
    )
    private val store = PhonePairingStore("5d1f2a3b-4c5d-4e6f-8a9b-0c1d2e3f4a5b")
    private val phone = WebSocketDeckRemote(
        sockets = KtorDeckSocketFactory(http),
        store = store,
        deviceName = "E2E Phone",
        scope = phoneScope,
        imageCache = object : KeyImageCache {
            override fun get(hash: String): ByteArray? = null

            override fun put(hash: String, bytes: ByteArray) = Unit
        },
        ioDispatcher = phoneThread,
        reconnectDelaysMs = listOf(50L),
    )
    private val desktop = DesktopEndpoint("127.0.0.1", port, "Test Mac")

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        withContext(phoneThread) { phone.disconnect() }
        companion.stop()
        phoneScope.cancel()
        phoneThread.close()
        companionScope.cancel()
        http.close()
        home.toFile().deleteRecursively()
    }

    private suspend inline fun <reified T : ConnectionState> awaitState(crossinline accept: (T) -> Boolean = { true }): T =
        withTimeout(TIMEOUT_MS) { phone.state.first { it is T && accept(it) } as T }

    private suspend fun press(keyId: String): PressResult = withContext(phoneThread) {
        val result = async(start = CoroutineStart.UNDISPATCHED) { phone.pressResults.first() }
        phone.press(keyId, KeyGesture.Tap)
        withTimeout(TIMEOUT_MS) { result.await() }
    }

    @Test
    fun `a phone pairs, presses a key, reconnects with its token, and is cut off by a revoke`(): Unit = runBlocking {
        Files.writeString(
            home.resolve("profile.json"),
            """{"name":"E2E","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"hi","slot":0,"label":"Hi","action":{"type":"text","text":"hi"}}]}]}""",
        )
        companion.start()
        assertEquals(port, (companion.status.value as ServerStatus.Running).port)

        // No token yet: the phone asks for the code shown on the computer.
        withContext(phoneThread) { phone.connect(desktop) }
        awaitState<ConnectionState.NeedsPairing>()
        withContext(phoneThread) { phone.pair(companion.pairingCode.value!!) }
        val connected = awaitState<ConnectionState.Connected>()
        val serverId = (companion.status.value as ServerStatus.Running).serverId
        assertEquals(serverId, connected.endpoint.serverId)
        assertEquals(listOf("hi"), connected.profile.pages.single().keys.map { it.id })
        assertNotNull(store.tokenFor(desktop.copy(serverId = serverId)))
        val stored = Json.parseToJsonElement(Files.readString(home.resolve("devices.json"))).jsonObject.toString()
        assertTrue(stored.contains("E2E Phone"))
        assertTrue(!stored.contains(store.tokenFor(desktop.copy(serverId = serverId))!!), "only the hash is stored")

        // A press runs the action on the computer.
        assertEquals(PressResult("hi", ok = true, message = null), press("hi"))
        assertEquals(1, runner.runs.size)
        assertEquals("text", Json.parseToJsonElement(builder.built.single().first.toString()).jsonObject["type"].toString().trim('"'))
        assertEquals(false, press("ghost").ok)

        // Reconnect: hello with the stored token, no pairing.
        withContext(phoneThread) { phone.disconnect() }
        awaitState<ConnectionState.Idle>()
        withContext(phoneThread) { phone.connect(desktop.copy(serverId = serverId)) }
        awaitState<ConnectionState.Connected>()
        assertTrue(companion.pairedDevices.value.single().deviceName == "E2E Phone")

        // Revoke on the computer: the phone is disconnected and must pair again.
        assertTrue(companion.revoke(store.deviceId))
        val revoked = awaitState<ConnectionState.NeedsPairing> { it.problem != null }
        assertEquals(PairingProblem.PairingRevoked, revoked.problem)
        assertNull(store.tokenFor(desktop.copy(serverId = serverId)))
    }

    /** The phone's pairing store (same keying rules as the app's), in memory. */
    private class PhonePairingStore(override val deviceId: String) : PairingStore {
        private val tokens = ConcurrentHashMap<String, String>()
        private val serverIds = ConcurrentHashMap<String, String>()
        private val remembered = mutableListOf<DesktopEndpoint>()

        override fun tokenFor(endpoint: DesktopEndpoint): String? = (endpoint.serverId ?: serverIds[endpoint.address])?.let(tokens::get)

        override fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String) {
            tokens[serverId] = token
            rememberServer(endpoint, serverId)
        }

        override fun rememberServer(endpoint: DesktopEndpoint, serverId: String) {
            serverIds[endpoint.address] = serverId
            synchronized(remembered) {
                remembered.removeAll { it.serverId == serverId }
                remembered.add(0, endpoint.copy(serverId = serverId))
            }
        }

        override fun forget(endpoint: DesktopEndpoint) {
            val serverId = endpoint.serverId ?: serverIds[endpoint.address] ?: return
            tokens.remove(serverId)
            synchronized(remembered) { remembered.removeAll { it.serverId == serverId } }
        }

        override fun rememberedComputers(): List<DesktopEndpoint> = synchronized(remembered) { remembered.toList() }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
