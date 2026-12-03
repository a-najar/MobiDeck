package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingInputInjector
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.type
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.settings.StoreSettingsApi
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** SETTINGS: the Settings screen's remote-input switches reach the running server (companion.ts setSettings). */
class DesktopCompanionSettingsTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val root = Files.createTempDirectory("mobideck-settings-")
    private val home = root.resolve("home")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val input = RecordingInputInjector()
    private val companion = DesktopCompanion(
        config = ServerConfig(port = ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1"),
        edges = CompanionEdges(FakeCommandBuilder(), RecordingActionRunner(), FakeDiscovery(), inputInjector = input, platform = Platform.Mac),
        scope = scope,
        reloadIntervalMs = 50,
        handshakeTimeoutMs = 2_000,
    )
    private val settings = StoreSettingsApi(FileSettingsStore(home), Platform.Mac, onRemoteInputChanged = companion::applySettings)

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        companion.stop()
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    private fun features(vararg names: String) = JsonArray(names.map(::JsonPrimitive))

    private suspend fun TestWsClient.nextOfType(type: String): JsonObject {
        while (true) next().takeIf { it.type == type }?.let { return it }
    }

    @Test
    fun `switching remote input re-advertises pointer and keyboard to connected phones and applies the speed`(): Unit = runBlocking {
        Files.createDirectories(home)
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":false,"pointerSpeed":1},"futureKey":{"kept":true}}""")
        companion.start()
        val port = assertIs<ServerStatus.Running>(companion.status.value).port
        val phone = TestWsClient.connect(port)
        phone.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        assertEquals(features("gestures", "profiles", "relay"), phone.nextOfType("welcome")["features"])

        assertEquals(SettingsResult.Saved, settings.setRemoteInput(true))
        assertEquals(features("gestures", "profiles", "relay", "pointer", "keyboard"), phone.nextOfType("features")["features"])

        assertEquals(SettingsResult.Saved, settings.setPointerSpeed(2.5))
        assertEquals(2.5, input.pointerSpeed)
        assertFalse(input.closed)

        assertEquals(SettingsResult.Saved, settings.setRemoteInput(false))
        assertEquals(features("gestures", "profiles", "relay"), phone.nextOfType("features")["features"])
        assertTrue(input.closed, "switching it off ends the input helper")
        assertTrue(input.released > 0, "and releases held buttons")
        assertTrue(Files.readString(home.resolve("settings.json")).contains("\"futureKey\""), "unknown keys survive")
        phone.close()
    }

    @Test
    fun `apply while stopped does nothing (start reads settings json)`(): Unit = runBlocking {
        companion.applySettings()
        assertEquals(ServerStatus.Stopped, companion.status.value)
        assertEquals(1.0, input.pointerSpeed)
    }
}
