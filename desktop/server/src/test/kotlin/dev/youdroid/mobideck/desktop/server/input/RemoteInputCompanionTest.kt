package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.ExecutionResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingInputInjector
import dev.youdroid.mobideck.desktop.server.session.TestWsClient
import dev.youdroid.mobideck.desktop.server.session.type
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** DesktopCompanion's remote-input wiring: settings.json → the injector's switch, and Accessibility blocks for the window. */
class RemoteInputCompanionTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val home = Files.createTempDirectory("mobideck-input-companion-")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val input = RecordingInputInjector()
    private val runner = RecordingActionRunner()
    private val companion = DesktopCompanion(
        config = ServerConfig(port = ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1"),
        edges = CompanionEdges(FakeCommandBuilder(), runner, FakeDiscovery(), inputInjector = input, platform = Platform.Mac),
        scope = scope,
    )

    @AfterTest
    fun tearDown(): Unit = runBlocking {
        companion.stop()
        scope.cancel()
        home.toFile().deleteRecursively()
    }

    @Test
    fun `start hands settings json's switch and speed to the injector, re-applied on each start`(): Unit = runBlocking {
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":false,"pointerSpeed":0.5}}""")
        companion.start()
        assertEquals(listOf(false), input.enabledChanges.toList())
        assertEquals(0.5, input.pointerSpeed)
        companion.stop()

        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":true,"pointerSpeed":3}}""")
        companion.start()
        assertEquals(listOf(false, true), input.enabledChanges.toList())
        assertEquals(3.0, input.pointerSpeed)
    }

    @Test
    fun `an invalid settings json switches remote input off on apply`(): Unit = runBlocking {
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":true,"pointerSpeed":1}}""")
        companion.start()
        Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":"yes"}}""")
        companion.applySettings()
        assertEquals(listOf(true, false), input.enabledChanges.toList())
    }

    @Test
    fun `a key refused by Accessibility emits a block for the window each time`(): Unit = runBlocking {
        Files.writeString(
            home.resolve("profile.json"),
            """{"name":"T","columns":1,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"k","slot":0,"label":"K","action":{"type":"text","text":"x"}}]}]}""",
        )
        runner.result = ExecutionResult(ok = false, message = "not allowed", accessibilityBlocked = true)
        val blocks = Collections.synchronizedList(mutableListOf<Unit>())
        val watcher = scope.launch { companion.accessibilityBlocks.collect { blocks += it } }
        companion.start()
        val client = TestWsClient.connect(assertIs<ServerStatus.Running>(companion.status.value).port)
        client.send("""{"type":"pair","v":1,"deviceId":"$device","deviceName":"Pixel 9","code":"${companion.pairingCode.value}"}""")
        repeat(4) { client.next() } // welcome, layout, strip (v1.2), profiles
        repeat(2) { i ->
            client.send("""{"type":"press","keyId":"k","requestId":"r-$i"}""")
            assertEquals("pressResult", client.next().type)
        }
        withTimeout(5_000) { while (blocks.size < 2) delay(10) }
        assertEquals(true, companion.accessibilityBlocked.value)
        watcher.cancel()
        client.close()
    }
}
