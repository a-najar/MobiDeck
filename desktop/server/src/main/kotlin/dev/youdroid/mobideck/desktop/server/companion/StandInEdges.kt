package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.ExecutionResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.discovery.Discovery
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

// Stand-ins for the OS edges (mDNS, command building, process execution) used by `Main.kt` until
// the real implementations from `discovery/` and `actions/` are wired in, and by `--dry-run`.
// None of them touches the OS.

/** No mDNS: phones connect by IP or QR code. */
class NoDiscovery(reason: String = "mDNS is not available in this build; connect by IP address") : Discovery {
    private val mutableStatus = MutableStateFlow<DiscoveryStatus>(DiscoveryStatus.Stopped)
    override val status: StateFlow<DiscoveryStatus> = mutableStatus.asStateFlow()
    private val failure = DiscoveryStatus.Failed(reason)

    override suspend fun advertise(identity: ServerIdentity, port: Int) {
        mutableStatus.value = failure
    }

    override suspend fun stop() {
        mutableStatus.value = DiscoveryStatus.Stopped
    }
}

/** Every action answers [message] (shown on the phone as the press result). */
class UnavailableCommandBuilder(private val message: String = "Actions are not available in this build yet") : CommandBuilder {
    override fun build(action: JsonObject, platform: Platform): BuildResult = BuildResult.Unavailable(message)
}

/** Dry run: one pseudo-command describing the action; pair with [LoggingActionRunner]. */
object DescribingCommandBuilder : CommandBuilder {
    override fun build(action: JsonObject, platform: Platform): BuildResult =
        BuildResult.Ok(listOf(Command(file = "dry-run", args = listOf(platform.name.lowercase(), action.toString()))))
}

/** Dry run: logs each command instead of starting a process and reports success. */
class LoggingActionRunner(private val logger: ServerLogger) : ActionRunner {
    override suspend fun run(commands: List<Command>): ExecutionResult {
        commands.forEach { logger.info("[dry run] ${it.file} ${it.args.joinToString(" ")}") }
        return ExecutionResult(ok = true)
    }
}
