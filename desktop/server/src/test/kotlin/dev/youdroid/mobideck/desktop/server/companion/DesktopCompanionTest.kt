package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.ExecutionResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.api.KeyFailureNotice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingInputInjector
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.code
import dev.youdroid.mobideck.desktop.server.session.str
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.storage.DeviceRecord
import dev.youdroid.mobideck.desktop.server.storage.FileDeviceStore
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit

class DesktopCompanionTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val root = Files.createTempDirectory("mobideck-companion-")
    private val home = root.resolve("home")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val discovery = FakeDiscovery()
    private val runner = RecordingActionRunner()
    private val companions = mutableListOf<DesktopCompanion>()

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun companion(port: Int = freePort(), input: RecordingInputInjector? = null, reloadIntervalMs: Long = 50) = DesktopCompanion(
        config = ServerConfig(port = port, home = home, host = "127.0.0.1"),
        edges = CompanionEdges(FakeCommandBuilder(), runner, discovery, inputInjector = input, platform = Platform.Mac),
        scope = scope,
        reloadIntervalMs = reloadIntervalMs,
        handshakeTimeoutMs = 2_000,
    ).also { companions += it }

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        companions.forEach { it.stop() }
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(10) }

    private fun writeProfile(label: String) {
        Files.createDirectories(home)
        Files.writeString(
            home.resolve("profile.json"),
            """{"name":"Mine","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"k","slot":0,"label":"$label","action":{"type":"text","text":"x"}}]}]}""",
        )
    }

    @Test
    fun `first run - private data folder, example profile, identity, code, discovery`(): Unit = runBlocking {
        val companion = companion()
        assertEquals(ServerStatus.Stopped, companion.status.value)
        assertNull(companion.pairingCode.value)
        companion.start()

        val running = assertIs<ServerStatus.Running>(companion.status.value)
        val profile = home.resolve("profile.json")
        assertEquals(DesktopCompanion.bundledExampleProfile(), Files.readString(profile), "the example, byte for byte")
        // Windows has no POSIX modes: the data folder under the user profile is private already, and the
        // first run above must not have crashed on that (PrivateFiles degrades to a no-op there).
        if (Platform.current() != Platform.Windows) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(home)))
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(profile)))
        }
        assertTrue(Files.exists(home.resolve("server.json")))
        assertEquals("My Deck", companion.currentProfile?.name)
        assertTrue(Regex("^\\d{6}$").matches(companion.pairingCode.value!!))
        assertEquals(listOf(running.serverId to running.port), discovery.advertised.map { it.first.serverId to it.second })
        assertIs<DiscoveryStatus.Advertising>(companion.discovery.value)

        companion.stop()
        assertEquals(ServerStatus.Stopped, companion.status.value)
        assertNull(companion.pairingCode.value)
        assertEquals(1, discovery.stops)
        companion.stop() // idempotent
    }

    @Test
    fun `a taken port ends in PortInUse, an invalid profile in ConfigError`(): Unit = runBlocking {
        ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { taken ->
            val companion = companion(port = taken.localPort)
            companion.start()
            assertEquals(ServerStatus.PortInUse(taken.localPort), companion.status.value)
        }
        Files.createDirectories(home)
        Files.writeString(home.resolve("profile.json"), """{"name":"","columns":0}""")
        val broken = companion()
        broken.start()
        val error = assertIs<ServerStatus.ConfigError>(broken.status.value)
        assertTrue(error.message.contains("columns"), error.message)
        Unit
    }

    @Test
    fun `a start that fails on a taken port leaves no strip, follow or live-key wiring behind`(): Unit = runBlocking {
        val companion = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { taken ->
            companion(port = taken.localPort).also { c ->
                repeat(3) {
                    c.start()
                    assertEquals(ServerStatus.PortInUse(taken.localPort), c.status.value)
                    assertEquals(Triple(0, 0, false), c.wiringForTests, "after failed start ${it + 1}")
                }
            }
        }
        // The port is free again: one start wires exactly one set, and stop releases it.
        companion.start()
        assertIs<ServerStatus.Running>(companion.status.value)
        assertEquals(Triple(1, 1, true), companion.wiringForTests)
        companion.stop()
        assertEquals(Triple(0, 0, false), companion.wiringForTests)
    }

    @Test
    fun `pairing, paired devices with connection state, rotate and revoke`(): Unit = runBlocking {
        val companion = companion()
        companion.start()
        val port = assertIs<ServerStatus.Running>(companion.status.value).port

        val code = companion.pairingCode.value!!
        companion.rotatePairingCode()
        assertTrue(Regex("^\\d{6}$").matches(companion.pairingCode.value!!), "rotated from $code")

        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        assertEquals("welcome", client.next().type)
        assertEquals("layout", client.next().type)
        assertEquals("strip", client.next().type) // v1.2: the strip follows the layout
        assertEquals("profiles", client.next().type)
        waitUntil { companion.pairedDevices.value.singleOrNull()?.connected == true }
        assertEquals("Pixel 9", companion.pairedDevices.value.single().deviceName)

        assertTrue(companion.revoke(device))
        assertEquals("PAIRING_REQUIRED", client.next().code)
        assertEquals(4003, client.closedCode())
        assertEquals(emptyList(), companion.pairedDevices.value)
        assertFalse(companion.revoke(device))
    }

    @Test
    fun `devices are listed newest pairing first, a revoke by another process disconnects`(): Unit = runBlocking {
        val store = FileDeviceStore(home)
        store.upsert(DeviceRecord("00000000-0000-4000-8000-000000000001", "Old", "a".repeat(64), "2025-01-01T00:00:00.000Z", "2025-01-01T00:00:00.000Z"))
        store.upsert(DeviceRecord("00000000-0000-4000-8000-000000000002", "New", "b".repeat(64), "2026-01-01T00:00:00.000Z", "2026-01-01T00:00:00.000Z"))
        val companion = companion()
        companion.start()
        assertEquals(listOf("New", "Old"), companion.pairedDevices.value.map { it.deviceName })

        val port = assertIs<ServerStatus.Running>(companion.status.value).port
        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        client.next()
        client.next()
        client.next() // strip (v1.2)
        client.next() // profiles (v1.4 decks)
        // `mobideck revoke` (or the Electron build) edits devices.json while we run.
        FileDeviceStore(home).remove(device)
        assertEquals("PAIRING_REQUIRED", client.next().code)
        assertEquals(4003, client.closedCode())
        waitUntil { companion.pairedDevices.value.size == 2 }
    }

    @Test
    fun `profile json reloads live - a valid edit reaches phones, an invalid one is reported and ignored`(): Unit = runBlocking {
        writeProfile("One")
        val companion = companion()
        companion.start()
        val port = assertIs<ServerStatus.Running>(companion.status.value).port
        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        client.next()
        client.next()
        client.next() // strip (v1.2)
        client.next() // profiles (v1.4 decks)

        writeProfile("Two")
        val layout = client.next()
        assertEquals("layout", layout.type)
        assertEquals("Two", layout["profile"]!!.jsonObject["pages"]!!.jsonArray[0].jsonObject["keys"]!!.jsonArray[0].jsonObject.str("label"))

        Files.writeString(home.resolve("profile.json"), """{"name":"Broken"""")
        val error = withTimeout(5_000) { companion.configErrors.first() }
        assertTrue(error.contains("invalid edit"), error)
        assertEquals("Two", companion.currentProfile?.pages?.single()?.keys?.single()?.label, "the last good profile stays")
        waitUntil { companion.configWarning.value != null }
        assertTrue(companion.configWarning.value!!.contains("invalid edit"))

        writeProfile("Three")
        assertEquals("layout", client.next().type)
        waitUntil { companion.configWarning.value == null }
    }

    @Test
    fun `an editor save reaches phones at once, not at the next poll, and keeps unknown keys`(): Unit = runBlocking {
        writeProfile("One")
        val companion = companion(reloadIntervalMs = 60_000)
        companion.start()
        val port = assertIs<ServerStatus.Running>(companion.status.value).port
        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        client.next()
        client.next()
        client.next() // strip (v1.2)
        client.next() // profiles (v1.4 decks)

        companion.editor.reload()
        assertIs<EditResult.Applied>(companion.editor.apply(ProfileEdit.RenameKey("k", "Edited")))

        val layout = withTimeout(5_000) { client.next() }
        assertEquals("layout", layout.type)
        assertEquals("Edited", companion.currentProfile?.pages?.single()?.keys?.single()?.label)
    }

    @Test
    fun `key failures are kept newest first, at most eight, and flag Accessibility`(): Unit = runBlocking {
        writeProfile("One")
        runner.result = ExecutionResult(ok = false, message = "not allowed", accessibilityBlocked = true)
        val companion = companion()
        companion.start()
        val port = assertIs<ServerStatus.Running>(companion.status.value).port
        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        client.next()
        client.next()
        client.next() // strip (v1.2)
        client.next() // profiles (v1.4 decks)
        assertFalse(companion.accessibilityBlocked.value)
        repeat(CompanionApi.MAX_RECENT_FAILURES + 2) { i ->
            client.send("""{"type":"press","keyId":"k","requestId":"r-$i"}""")
            assertEquals("pressResult", client.next().type)
        }
        assertEquals(CompanionApi.MAX_RECENT_FAILURES, companion.recentFailures.value.size)
        assertEquals(KeyFailureNotice("k", "not allowed", companion.recentFailures.value.first().atMillis, accessibilityBlocked = true), companion.recentFailures.value.first())
        assertTrue(companion.accessibilityBlocked.value)
    }

    @Test
    fun `stop closes the remote-input helper, an edge signal flags Accessibility`(): Unit = runBlocking {
        val input = RecordingInputInjector()
        val blocked = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val companion = DesktopCompanion(
            config = ServerConfig(port = freePort(), home = home, host = "127.0.0.1"),
            edges = CompanionEdges(FakeCommandBuilder(), runner, discovery, inputInjector = input, platform = Platform.Mac, accessibilityBlocked = blocked),
            scope = scope,
            reloadIntervalMs = 50,
        ).also { companions += it }
        companion.start()
        blocked.emit(Unit)
        waitUntil { companion.accessibilityBlocked.value }
        companion.stop()
        assertTrue(input.closed, "the helper process does not outlive the server")
    }

    @Test
    fun `a corrupt devices json at start does not stop profile hot reload`(): Unit = runBlocking {
        writeProfile("One")
        Files.writeString(home.resolve("devices.json"), "{}")
        val companion = companion()
        companion.start()
        assertIs<ServerStatus.Running>(companion.status.value)
        writeProfile("Two")
        waitUntil { companion.currentProfile?.pages?.single()?.keys?.single()?.label == "Two" }
    }

    @Test
    fun `settings json - remote input advertises pointer and keyboard only with an injector, unknown keys untouched`(): Unit = runBlocking {
        Files.createDirectories(home)
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":true,"pointerSpeed":2},"futureKey":1}""")
        val input = RecordingInputInjector()
        val companion = companion(input = input)
        companion.start()
        val port = assertIs<ServerStatus.Running>(companion.status.value).port
        assertEquals(2.0, input.pointerSpeed)
        val client = TestWsClient.connect(port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        val welcome = client.next()
        assertEquals(JsonArray(listOf("gestures", "profiles", "relay", "pointer", "keyboard").map(::JsonPrimitive)), welcome["features"])
        assertEquals("""{"remoteInput":{"enabled":true,"pointerSpeed":2},"futureKey":1}""", Files.readString(home.resolve("settings.json")))
        companion.stop()

        val noInjector = companion()
        noInjector.start()
        val client2 = TestWsClient.connect(assertIs<ServerStatus.Running>(noInjector.status.value).port)
        client2.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${noInjector.pairingCode.value}"}""")
        assertEquals(JsonArray(listOf("gestures", "profiles", "relay").map(::JsonPrimitive)), client2.next()["features"])
    }

    @Test
    fun `an invalid settings json is reported and the defaults apply`(): Unit = runBlocking {
        Files.createDirectories(home)
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":"yes"}}""")
        val companion = companion(input = RecordingInputInjector())
        companion.start()
        assertIs<ServerStatus.Running>(companion.status.value)
        assertNotNull(companion.configErrors.replayCache.singleOrNull()).also { assertTrue(it.contains("remoteInput.enabled"), it) }
    }
}
