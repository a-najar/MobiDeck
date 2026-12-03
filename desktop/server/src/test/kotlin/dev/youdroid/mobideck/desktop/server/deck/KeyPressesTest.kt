package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.ExecutionResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** `routeKeyPress` and the build → run tail of `handlePress` (server.ts). */
class KeyPressesTest {
    private fun action(text: String) = Json.parseToJsonElement("""{"type":"text","text":"$text"}""").jsonObject
    private val tap = action("tap")
    private val key = ConfigKey("k", 0, "K", action = tap)

    @Test
    fun `tap runs the action, gestures run theirs or explain`() {
        assertEquals(KeyRoute.Run(tap), routeKeyPress(key, Gestures.TAP))
        assertEquals(KeyRoute.Done(false, "This key has no hold action"), routeKeyPress(key, Gestures.HOLD))
        assertEquals(KeyRoute.Done(false, "This key has no double-tap action"), routeKeyPress(key, Gestures.DOUBLE))
        val gestures = key.copy(holdAction = action("hold"), doubleAction = action("double"))
        assertEquals(KeyRoute.Run(action("hold")), routeKeyPress(gestures, Gestures.HOLD))
        assertEquals(KeyRoute.Run(action("double")), routeKeyPress(gestures, Gestures.DOUBLE))
    }

    @Test
    fun `folder and back keys ask for an app update, toggles go to the live service, live keys are display-only`() {
        val update = KeyRoute.Done(false, "Update MobiDeck on your phone to open folders")
        assertEquals(update, routeKeyPress(ConfigKey("f", 0, "F", folder = "apps"), Gestures.TAP))
        assertEquals(update, routeKeyPress(ConfigKey("b", 0, "B", back = true), Gestures.HOLD))
        val toggle = ConfigKey("t", 0, "T", toggle = JsonObject(emptyMap()))
        assertEquals(KeyRoute.Toggle(toggle), routeKeyPress(toggle, Gestures.TAP), "a toggle's tap goes to the live-key service")
        assertEquals(KeyRoute.Done(true), routeKeyPress(ConfigKey("l", 0, "L", live = JsonObject(emptyMap())), Gestures.TAP))
        assertEquals(KeyRoute.Run(tap), routeKeyPress(ConfigKey("l", 0, "L", live = JsonObject(emptyMap()), action = tap), Gestures.TAP))
    }

    @Test
    fun `execution builds for this platform, runs, and never throws`() = runBlocking {
        val builder = FakeCommandBuilder()
        val runner = RecordingActionRunner()
        val execution = ActionExecution(builder, runner, Platform.Mac)
        assertEquals(RunOutcome.Ran(ok = true), execution.run(tap))
        assertEquals(listOf(tap to Platform.Mac), builder.built)
        assertEquals(1, runner.runs.size)

        runner.result = ExecutionResult(ok = false, message = "blocked", accessibilityBlocked = true)
        assertEquals(RunOutcome.Ran(false, "blocked", true), execution.run(tap))

        builder.unavailable = "Not available on this computer"
        assertEquals(RunOutcome.Unavailable("Not available on this computer"), execution.run(tap))
        assertEquals(2, runner.runs.size, "nothing runs when the build is unavailable")

        val throwing = ActionExecution(FakeCommandBuilder(), object : dev.youdroid.mobideck.desktop.server.actions.ActionRunner {
            override suspend fun run(commands: List<Command>): ExecutionResult = error("boom")
        }, Platform.Mac)
        assertIs<RunOutcome.Threw>(throwing.run(tap))
        Unit
    }
}
