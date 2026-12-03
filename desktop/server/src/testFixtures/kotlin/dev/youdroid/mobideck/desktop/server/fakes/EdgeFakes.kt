package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.ExecutionResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.discovery.Discovery
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.input.ClickState
import dev.youdroid.mobideck.desktop.server.input.InputInjector
import dev.youdroid.mobideck.desktop.server.input.InputOutcome
import dev.youdroid.mobideck.desktop.server.input.REMOTE_INPUT_OFF
import dev.youdroid.mobideck.desktop.server.input.Modifier
import dev.youdroid.mobideck.desktop.server.input.PointerButton
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

/** Records what would be advertised; never opens a socket. */
class FakeDiscovery : Discovery {
    private val mutableStatus = MutableStateFlow<DiscoveryStatus>(DiscoveryStatus.Stopped)
    override val status: StateFlow<DiscoveryStatus> = mutableStatus.asStateFlow()

    val advertised = mutableListOf<Pair<ServerIdentity, Int>>()
    var stops = 0
        private set

    override suspend fun advertise(identity: ServerIdentity, port: Int) {
        advertised += identity to port
        mutableStatus.value = DiscoveryStatus.Advertising(identity.serverName, listOf("192.168.1.20"))
    }

    override suspend fun stop() {
        stops++
        mutableStatus.value = DiscoveryStatus.Stopped
    }

    /** Simulates a blocked multicast socket / failed announce. */
    fun fail(reason: String) {
        mutableStatus.value = DiscoveryStatus.Failed(reason)
    }
}

/** Dry-run runner: records every batch and answers with [result]. */
class RecordingActionRunner(var result: ExecutionResult = ExecutionResult(ok = true)) : ActionRunner {
    val runs = mutableListOf<List<Command>>()

    override suspend fun run(commands: List<Command>): ExecutionResult {
        runs += commands
        return result
    }
}

/** Answers every action with one `echo <type>` command, or [unavailable] when set. */
class FakeCommandBuilder(var unavailable: String? = null) : CommandBuilder {
    val built = mutableListOf<Pair<JsonObject, Platform>>()

    override fun build(action: JsonObject, platform: Platform): BuildResult {
        built += action to platform
        unavailable?.let { return BuildResult.Unavailable(it) }
        return BuildResult.Ok(listOf(Command("echo", listOf(action["type"].toString()))))
    }
}

/**
 * Records input events in order; never touches the real pointer or keyboard. Keeps the port's on/off
 * promise: while switched off events are refused with [REMOTE_INPUT_OFF] and not recorded; switching
 * off releases held buttons and closes the helper.
 */
class RecordingInputInjector(var outcome: InputOutcome = InputOutcome.OK) : InputInjector {
    val events: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    /** While set, every injection waits for it (a helper that is slow to answer). */
    @Volatile var gate: CompletableDeferred<Unit>? = null

    /** Injections that started (including ones still waiting on [gate]). */
    @Volatile var started = 0
        private set
    var pointerSpeed = 1.0
        private set
    var released = 0
        private set
    var closed = false
        private set

    @Volatile var enabled = true
        private set

    /** Every [setEnabled] call, in order. */
    val enabledChanges: MutableList<Boolean> = java.util.Collections.synchronizedList(mutableListOf())

    override fun setPointerSpeed(multiplier: Double) {
        pointerSpeed = multiplier
    }

    override fun setEnabled(enabled: Boolean) {
        enabledChanges += enabled
        this.enabled = enabled
        // [closed]: the helper is stopped now; switching on lets a fresh one start on the next event.
        closed = !enabled
        if (!enabled) releaseAll()
    }

    override suspend fun pointer(dx: Double, dy: Double) = record("pointer $dx $dy")

    override suspend fun scroll(dx: Double, dy: Double) = record("scroll $dx $dy")

    override suspend fun click(button: PointerButton, state: ClickState) = record("click ${button.wire} ${state.wire}")

    override suspend fun typeText(text: String) = record("typeText $text")

    override suspend fun typeKey(key: String, modifiers: List<Modifier>) = record("typeKey $key ${modifiers.joinToString("+") { it.wire }}")

    override fun releaseAll() {
        released++
    }

    override fun close() {
        closed = true
    }

    private suspend fun record(event: String): InputOutcome {
        started++
        gate?.await()
        if (!enabled) return InputOutcome(ok = false, message = REMOTE_INPUT_OFF)
        events += event
        return outcome
    }
}
