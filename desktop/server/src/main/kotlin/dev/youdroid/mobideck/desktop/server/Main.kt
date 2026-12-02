package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.session.NotReadySessionHandler
import java.net.BindException
import kotlin.system.exitProcess
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

/** Headless companion: `mobideck-server start [--port N]` (development and CI). */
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

private fun start(command: CliCommand.Start): Unit = runBlocking {
    val config = ServerConfig(port = command.port)
    // Phase 1: the listener only. SERVER-CORE replaces NotReadySessionHandler with the session layer
    // (and wires DesktopCompanion: stores in config.home, discovery, actions).
    val server = DeckServer(config, NotReadySessionHandler)
    try {
        server.start()
    } catch (e: BindException) {
        System.err.println("mobideck-server: port ${config.port} is in use (${e.message})")
        exitProcess(1)
    }
    println("MobiDeck server listening on ${config.host}:${server.boundPort} (data: ${config.home})")
    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { server.stop() } })
    awaitCancellation()
}

sealed interface CliCommand {
    data class Start(val port: Int) : CliCommand

    data class Usage(val error: String? = null) : CliCommand
}

/** Pure argument parsing. */
fun parseCli(args: List<String>): CliCommand {
    if (args.isEmpty() || args.first() in setOf("help", "--help", "-h")) return CliCommand.Usage()
    if (args.first() != "start") return CliCommand.Usage("unknown command \"${args.first()}\"")
    var port = ServerConfig.DEV_PORT
    var i = 1
    while (i < args.size) {
        when (args[i]) {
            "--port" -> {
                port = args.getOrNull(i + 1)?.toIntOrNull()?.takeIf { it in 1..MAX_PORT }
                    ?: return CliCommand.Usage("--port needs a number between 1 and $MAX_PORT")
                i += 2
            }
            else -> return CliCommand.Usage("unknown option \"${args[i]}\"")
        }
    }
    return CliCommand.Start(port)
}

private const val MAX_PORT = 65535

private val USAGE = """
    Usage: mobideck-server start [--port N]

      start        Run the MobiDeck companion server (WebSocket, path /).
      --port N     Port to listen on (default ${ServerConfig.DEV_PORT}).

    Data folder: ${'$'}MOBIDECK_HOME, else ~/.mobideck.
""".trimIndent()
