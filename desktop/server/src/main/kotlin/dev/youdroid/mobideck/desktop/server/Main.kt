package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.companion.isolatedEdges
import dev.youdroid.mobideck.desktop.server.companion.systemEdges
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import kotlin.system.exitProcess
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Headless companion: `mobideck-server start [--port N] [--dry-run] [--no-os]` (development and CI). */
fun main(args: Array<String>) {
    when (val command = parseCli(args.toList())) {
        is CliCommand.Start -> runHeadless(command)
        is CliCommand.Usage -> printUsage(command)
    }
}

/** Prints [usage] (and the error, if any); exits with status 2 on an error. Shared with the packaged app's `--headless`. */
fun printUsage(command: CliCommand.Usage, program: String = "mobideck-server", usage: String = usage(program, ServerConfig.DEV_PORT)) {
    command.error?.let { System.err.println("$program: $it") }
    println(usage)
    if (command.error != null) exitProcess(2)
}

/**
 * The OS edges for the CLI: the real mDNS advertiser, command builder and input helper. With
 * `--dry-run`, key actions are built and logged instead of run and remote input is not posted; with
 * `--no-os`, every OS edge is off ([isolatedEdges]).
 */
internal fun cliEdges(command: CliCommand.Start, logger: ServerLogger): CompanionEdges =
    if (command.noOs) isolatedEdges(logger) else systemEdges(dryRun = command.dryRun, logger = logger)

/**
 * Runs the companion with no window or tray until the process is stopped (SIGTERM / Ctrl-C stop it
 * cleanly). Used by this module's CLI and by the packaged app's `--headless start …` (phase 6, CI
 * and agent checks of the bundle). Exits the process with status 1 when the server cannot start.
 */
fun runHeadless(command: CliCommand.Start, program: String = "mobideck-server"): Unit = runBlocking {
    val config = ServerConfig(port = command.port)
    val logger = ServerLogger.STDOUT
    val companion = DesktopCompanion(config, cliEdges(command, logger))
    companion.start()
    when (val status = companion.status.value) {
        is ServerStatus.Running -> println("MobiDeck server \"${status.serverName}\" listening on ${config.host}:${status.port} (data: ${config.home})")
        is ServerStatus.PortInUse -> fail(program, "port ${status.port} is in use")
        is ServerStatus.ConfigError -> fail(program, status.message)
        is ServerStatus.Failed -> fail(program, status.message)
        else -> fail(program, "did not start ($status)")
    }
    launch { companion.pairingCode.collect { code -> code?.let { println("Pairing code: ${it.chunked(3).joinToString(" ")}") } } }
    launch { companion.pairedDevices.drop(1).collect { list -> println("Paired phones: ${list.joinToString { "${it.deviceName}${if (it.connected) " (connected)" else ""}" }.ifEmpty { "none" }}") } }
    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { companion.stop() } })
    awaitCancellation()
}

private fun fail(program: String, message: String): Nothing {
    System.err.println("$program: $message")
    exitProcess(1)
}

sealed interface CliCommand {
    /** [noOs] implies [dryRun]: no OS edge at all (see [isolatedEdges]). */
    data class Start(val port: Int, val dryRun: Boolean = false, val noOs: Boolean = false) : CliCommand

    data class Usage(val error: String? = null) : CliCommand
}

/** Pure argument parsing; `start` without `--port` listens on [defaultPort] (the packaged app passes its channel's port). */
fun parseCli(args: List<String>, defaultPort: Int = ServerConfig.DEV_PORT): CliCommand {
    if (args.isEmpty() || args.first() in setOf("help", "--help", "-h")) return CliCommand.Usage()
    if (args.first() != "start") return CliCommand.Usage("unknown command \"${args.first()}\"")
    var port = defaultPort
    var dryRun = false
    var noOs = false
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
            "--no-os" -> {
                noOs = true
                dryRun = true
                i += 1
            }
            else -> return CliCommand.Usage("unknown option \"${args[i]}\"")
        }
    }
    return CliCommand.Start(port, dryRun, noOs)
}

private const val MAX_PORT = 65535

/** The `start` usage text for [program] (`mobideck-server`, or the packaged app's `--headless`). */
fun usage(program: String, defaultPort: Int): String = """
    Usage: $program start [--port N] [--dry-run] [--no-os]

      start        Run the MobiDeck companion server (WebSocket, path /).
      --port N     Port to listen on (default $defaultPort).
      --dry-run    Log what a key would run instead of running it; remote input is not posted.
      --no-os      Every OS edge off (implies --dry-run): no mDNS, input helper, clipboard,
                   osascript readers or camera link; for checks that must not prompt.

    Data folder: ${'$'}MOBIDECK_HOME, else ~/.mobideck.
""".trimIndent()
