package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DescribingCommandBuilder
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.companion.LoggingActionRunner
import dev.youdroid.mobideck.desktop.server.companion.NoDiscovery
import dev.youdroid.mobideck.desktop.server.companion.UnavailableCommandBuilder
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import kotlin.system.exitProcess
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Headless companion: `mobideck-server start [--port N] [--dry-run]` (development and CI). */
fun main(args: Array<String>) {
    when (val command = parseCli(args.toList())) {
        is CliCommand.Start -> start(command)
        is CliCommand.Usage -> {
            command.error?.let { System.err.println("mobideck-server: $it") }
            println(USAGE)
            if (command.error != null) exitProcess(2)
        }
    }
}

/**
 * The OS edges for the CLI. The real mDNS advertiser and command builder / process runner live in
 * `discovery/` and `actions/` (DISCOVERY-ACTIONS); until they are wired here, keys answer "not
 * available" and phones connect by IP. `--dry-run` logs what a key would run instead.
 */
internal fun cliEdges(command: CliCommand.Start, logger: ServerLogger): CompanionEdges = CompanionEdges(
    commandBuilder = if (command.dryRun) DescribingCommandBuilder else UnavailableCommandBuilder(),
    actionRunner = LoggingActionRunner(logger),
    discovery = NoDiscovery(),
    logger = logger,
)

private fun start(command: CliCommand.Start): Unit = runBlocking {
    val config = ServerConfig(port = command.port)
    val logger = ServerLogger.STDOUT
    val companion = DesktopCompanion(config, cliEdges(command, logger))
    companion.start()
    when (val status = companion.status.value) {
        is ServerStatus.Running -> println("MobiDeck server \"${status.serverName}\" listening on ${config.host}:${status.port} (data: ${config.home})")
        is ServerStatus.PortInUse -> fail("port ${status.port} is in use")
        is ServerStatus.ConfigError -> fail(status.message)
        is ServerStatus.Failed -> fail(status.message)
        else -> fail("did not start ($status)")
    }
    launch { companion.pairingCode.collect { code -> code?.let { println("Pairing code: ${it.chunked(3).joinToString(" ")}") } } }
    launch { companion.pairedDevices.drop(1).collect { list -> println("Paired phones: ${list.joinToString { "${it.deviceName}${if (it.connected) " (connected)" else ""}" }.ifEmpty { "none" }}") } }
    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { companion.stop() } })
    awaitCancellation()
}

private fun fail(message: String): Nothing {
    System.err.println("mobideck-server: $message")
    exitProcess(1)
}

sealed interface CliCommand {
    data class Start(val port: Int, val dryRun: Boolean = false) : CliCommand

    data class Usage(val error: String? = null) : CliCommand
}

/** Pure argument parsing. */
fun parseCli(args: List<String>): CliCommand {
    if (args.isEmpty() || args.first() in setOf("help", "--help", "-h")) return CliCommand.Usage()
    if (args.first() != "start") return CliCommand.Usage("unknown command \"${args.first()}\"")
    var port = ServerConfig.DEV_PORT
    var dryRun = false
    var i = 1
    while (i < args.size) {
        when (args[i]) {
            "--port" -> {
                port = args.getOrNull(i + 1)?.toIntOrNull()?.takeIf { it in 1..MAX_PORT }
                    ?: return CliCommand.Usage("--port needs a number between 1 and $MAX_PORT")
                i += 2
            }
            "--dry-run" -> {
                dryRun = true
                i += 1
            }
            else -> return CliCommand.Usage("unknown option \"${args[i]}\"")
        }
    }
    return CliCommand.Start(port, dryRun)
}

private const val MAX_PORT = 65535

private val USAGE = """
    Usage: mobideck-server start [--port N] [--dry-run]

      start        Run the MobiDeck companion server (WebSocket, path /).
      --port N     Port to listen on (default ${ServerConfig.DEV_PORT}).
      --dry-run    Log what a key would run instead of running it.

    Data folder: ${'$'}MOBIDECK_HOME, else ~/.mobideck.
""".trimIndent()
