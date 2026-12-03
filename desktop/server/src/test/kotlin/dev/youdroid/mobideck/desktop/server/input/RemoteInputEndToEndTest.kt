package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.data.remote.KtorDeckSocketFactory
import dev.youdroid.mobideck.data.remote.WebSocketDeckRemote
import dev.youdroid.mobideck.data.remote.deckHttpClient
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.settings.StoreSettingsApi
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import dev.youdroid.mobideck.domain.remote.ClickState as PhoneClickState
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.KeyModifier
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PointerButton as PhonePointerButton
import dev.youdroid.mobideck.protocol.ServerFeatureNames
import io.ktor.client.engine.okhttp.OkHttp
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Trackpad and keyboard end to end: the phone's own client (`:shared:core` WebSocketDeckRemote) →
 * the Kotlin companion's sessions → the real [HelperInputInjector] and [HelperInputBackend] → helper
 * lines written to a fake child process (nothing is ever posted). The Settings switch goes through
 * [StoreSettingsApi] and settings.json in a temp MOBIDECK_HOME, exactly as the window's does.
 */
class RemoteInputEndToEndTest {
    private val home = Files.createTempDirectory("mobideck-input-e2e-")
    private val companionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val phoneThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val phoneScope = CoroutineScope(SupervisorJob() + phoneThread)
    private val http = deckHttpClient(OkHttp)
    private val port = ServerSocket(0).use { it.localPort }

    /** Answers "ax" (macOS refused the event) while [refuse] is set, else "ok". */
    @Volatile private var refuse = false
    private val helper = FakeHelperSpawner { if (refuse) "ax" else "ok" }
    private val lines: List<String> get() = synchronized(helper.lines) { helper.lines.toList() }
    private val blockedSignals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val injector = HelperInputInjector(
        HelperInputBackend(Platform.Mac, helper),
        companionScope,
        responsibleApp = { "Terminal" },
        onAccessibilityBlocked = { blockedSignals.tryEmit(Unit) },
    )
    private val companion = DesktopCompanion(
        config = ServerConfig(port = port, home = home, host = "127.0.0.1"),
        edges = CompanionEdges(
            FakeCommandBuilder(),
            RecordingActionRunner(),
            FakeDiscovery(),
            inputInjector = injector,
            platform = Platform.Mac,
            accessibilityBlocked = blockedSignals,
        ),
        scope = companionScope,
    )
    private val settings = StoreSettingsApi(FileSettingsStore(home), Platform.Mac, onRemoteInputChanged = companion::applySettings)
    private val phone = WebSocketDeckRemote(
        sockets = KtorDeckSocketFactory(http),
        store = PhonePairingStore("5d1f2a3b-4c5d-4e6f-8a9b-0c1d2e3f4a5b"),
        deviceName = "E2E Phone",
        scope = phoneScope,
        imageCache = object : KeyImageCache {
            override fun get(hash: String): ByteArray? = null

            override fun put(hash: String, bytes: ByteArray) = Unit
        },
        ioDispatcher = phoneThread,
        reconnectDelaysMs = listOf(50L),
    )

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

    private suspend fun connectPhone() {
        companion.start()
        withContext(phoneThread) { phone.connect(DesktopEndpoint("127.0.0.1", port, "Test Mac")) }
        withTimeout(TIMEOUT_MS) { phone.state.first { it is ConnectionState.NeedsPairing } }
        withContext(phoneThread) { phone.pair(companion.pairingCode.value!!) }
        withTimeout(TIMEOUT_MS) { phone.state.first { it is ConnectionState.Connected } }
    }

    private suspend fun awaitFeatures(accept: (Set<String>) -> Boolean) = withTimeout(TIMEOUT_MS) { phone.serverFeatures.first(accept) }

    private suspend fun waitFor(condition: () -> Boolean) = withTimeout(TIMEOUT_MS) { while (!condition()) delay(10) }

    private suspend fun onPhone(block: WebSocketDeckRemote.() -> Unit) = withContext(phoneThread) { phone.block() }

    private fun moved(prefix: String): Pair<Int, Int> = lines.filter { it.startsWith(prefix) }
        .map { it.split(" ").let { (_, x, y) -> x.toInt() to y.toInt() } }
        .fold(0 to 0) { (ax, ay), (x, y) -> ax + x to ay + y }

    @Test
    fun `switching remote input on reaches the phone, which moves, clicks and types through the helper`(): Unit = runBlocking {
        connectPhone()
        assertTrue(ServerFeatureNames.POINTER !in phone.serverFeatures.value, "off by default")
        assertEquals(0, helper.specs.size, "no helper process before anything is typed")

        assertEquals(SettingsResult.Saved, settings.setPointerSpeed(2.0))
        assertEquals(SettingsResult.Saved, settings.setRemoteInput(true))
        awaitFeatures { ServerFeatureNames.POINTER in it && ServerFeatureNames.KEYBOARD in it }

        onPhone {
            repeat(10) { movePointer(3f, -1f) }
            scroll(0f, 4f)
            click(PhonePointerButton.Left, PhoneClickState.Down)
            click(PhonePointerButton.Left, PhoneClickState.Up)
            typeText("hé")
            typeKey("a", setOf(KeyModifier.Cmd))
        }
        waitFor { lines.any { it.startsWith("k ") } }
        assertEquals(60 to -20, moved("m "), "every delta arrives (coalesced by the phone), scaled by the pointer speed")
        assertEquals(0 to 8, moved("s "))
        val ordered = lines.filter { !it.startsWith("m ") && !it.startsWith("s ") }
        assertEquals(listOf("b l d", "b l u", "t ${Base64.getEncoder().encodeToString("hé".toByteArray())}"), ordered.take(3))
        assertTrue(ordered[3].startsWith("k "), ordered[3])
        assertTrue(lines.indexOf("b l d") > lines.indexOfLast { it.startsWith("m ") }, "the click lands where the pointer was moved to")
        assertEquals(1, helper.specs.size, "one persistent helper")
        assertEquals("/usr/bin/osascript", helper.specs.single().file)
    }

    @Test
    fun `the phone paces keys to the desktop's 30 per second, so a burst of 45 arrives whole`(): Unit = runBlocking {
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":true,"pointerSpeed":1}}""")
        connectPhone()
        awaitFeatures { ServerFeatureNames.KEYBOARD in it }
        onPhone { repeat(45) { typeKey("backspace") } }
        withTimeout(TIMEOUT_MS) { while (lines.count { it.startsWith("k ") } < 45) delay(20) }
        delay(200)
        assertEquals(45, lines.count { it.startsWith("k ") }, "none dropped by the server's 30/s limit, none duplicated")
    }

    @Test
    fun `switching off tells the phone at once, lets go of a held button and stops the helper`(): Unit = runBlocking {
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":true,"pointerSpeed":1},"futureKey":[1]}""")
        connectPhone()
        awaitFeatures { ServerFeatureNames.POINTER in it }
        onPhone { click(PhonePointerButton.Left, PhoneClickState.Down) }
        waitFor { "b l d" in lines }

        assertEquals(SettingsResult.Saved, settings.setRemoteInput(false))
        waitFor { "b l u" in lines }
        awaitFeatures { ServerFeatureNames.POINTER !in it && ServerFeatureNames.KEYBOARD !in it }
        assertTrue(helper.children.single().ended, "the helper's stdin was closed")
        onPhone { movePointer(5f, 5f) } // not advertised: the phone does not even send it
        delay(200)
        assertEquals(listOf("b l d", "b l u"), lines)
        assertTrue(Files.readString(home.resolve("settings.json")).contains("futureKey"), "unknown keys survive")

        // On again: a fresh helper process.
        assertEquals(SettingsResult.Saved, settings.setRemoteInput(true))
        awaitFeatures { ServerFeatureNames.POINTER in it }
        onPhone { click(PhonePointerButton.Right) }
        waitFor { lines.size >= 4 }
        assertEquals(listOf("b r d", "b r u"), lines.drop(2))
        assertEquals(2, helper.children.size)
    }

    @Test
    fun `macOS refusing the events flags Accessibility for the window, once per interval`(): Unit = runBlocking {
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":true,"pointerSpeed":1}}""")
        connectPhone()
        awaitFeatures { ServerFeatureNames.KEYBOARD in it }
        val blocks = Collections.synchronizedList(mutableListOf<Unit>())
        val watcher = companionScope.launch { companion.accessibilityBlocks.collect { blocks += it } }
        delay(50) // the collector is subscribed
        refuse = true
        onPhone { repeat(3) { typeKey("enter") } }
        waitFor { companion.accessibilityBlocked.value }
        waitFor { lines.count { it.startsWith("k ") } == 3 }
        delay(200)
        assertEquals(1, blocks.size, "the helper reports a block at most once per ${HelperInputInjector.FAILURE_REPORT_INTERVAL_MS} ms")
        watcher.cancel()
    }

    /** The phone's pairing store, in memory (same as EndToEndTest's). */
    private class PhonePairingStore(override val deviceId: String) : PairingStore {
        private val tokens = ConcurrentHashMap<String, String>()
        private val serverIds = ConcurrentHashMap<String, String>()

        override fun tokenFor(endpoint: DesktopEndpoint): String? = (endpoint.serverId ?: serverIds[endpoint.address])?.let(tokens::get)

        override fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String) {
            tokens[serverId] = token
            rememberServer(endpoint, serverId)
        }

        override fun rememberServer(endpoint: DesktopEndpoint, serverId: String) {
            serverIds[endpoint.address] = serverId
        }

        override fun forget(endpoint: DesktopEndpoint) {
            (endpoint.serverId ?: serverIds[endpoint.address])?.let(tokens::remove)
        }

        override fun rememberedComputers(): List<DesktopEndpoint> = emptyList()
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
