package dev.youdroid.mobideck.desktop.server.dev

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.catalog.ActionParams
import dev.youdroid.mobideck.desktop.server.catalog.CatalogBuild
import dev.youdroid.mobideck.desktop.server.catalog.CatalogContext
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.companion.systemEdges
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.camera.CameraPorts
import dev.youdroid.mobideck.desktop.server.fakes.FakeCameraExtension
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeFrontmostApp
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.input.InputInjector
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Dev-only end-to-end harness: the headless companion in a dry run (key actions, level setters and
 * remote input are logged, never posted), with the frontmost app driven from stdin instead of the
 * real watcher, and deck edits through the companion's own editor API. Never the real ~/.mobideck.
 *
 * `./gradlew :desktop:server:e2eHarness --args="--port 7712"` with MOBIDECK_HOME set; stdin commands:
 * - `add <catalogEntryId> [pageId]`  (e.g. `add live-clock`, `add toggle-mute`)
 * - `customtoggle`                   adds an on/off key with its own state (dry-run openUrl actions)
 * - `page <name>`                    adds a page
 * - `strip <control,control,…>`      turns the strip on with these controls
 * - `follow <pageId> <match>`        follow-the-app rule (and switches following on)
 * - `front <name> [bundleId]`        reports that app as frontmost
 * - `applysettings`                  re-reads settings.json (e.g. after switching remote input on)
 * - `code`                         prints the current pairing code
 * - `paused`                       seconds left of a pairing pause (0 = not paused)
 * - `newcode`                      "New code" as the window's button (lifts a pairing pause)
 * - relay (v1.6; a fake clipboard, received files in `$MOBIDECK_HOME/downloads`):
 *   `copy <text>` puts text on the fake clipboard, `pasted` prints what other computers wrote to it,
 *   `peers`, `sendclip [serverId]`, `send <path> [path…]` (to the only other computer),
 *   `transfers`, `cancel <id>`, `mkfile <path> <bytes>` (random), `sha <path>`, `downloads`
 * - clipboard history (v1.4): `history [on|off [max]]`, `clippage` (adds the Clipboard page),
 *   `snippet <name> <text>`; `copy <text>` feeds the history too
 * - webcam (v1.5, phase 5): `ext` prints the fake extension's connections / frames / last control,
 *   `extdemand <json>` sends it a demand (e.g. `extdemand {"want":true,"width":1280,"height":720,"fps":30}`),
 *   `extdrop` drops its connections, `webcam` prints the window's camera status
 * - flags: `--port <n>`; `--real-readers` re-enables the read-only system readers (default: all faked);
 *   camera (phase 5, [HarnessCameraFlags]): `--camera-port <n>` the extension link (default 7721),
 *   `--webcam-port <n>` the MJPEG server (default 7722), `--fake-extension` runs an in-process
 *   [FakeCameraExtension] on the camera port. Never 7719 / 7720 (the real extension and OBS stream).
 * - `quit`
 */
fun main(args: Array<String>): Unit = runBlocking {
    val home = System.getenv("MOBIDECK_HOME")?.takeIf { it.isNotBlank() } ?: fail("set MOBIDECK_HOME to a temp folder")
    if (Paths.get(home).toAbsolutePath().normalize() == Paths.get(System.getProperty("user.home"), ".mobideck")) fail("refusing the real ~/.mobideck")
    val port = args.indexOf("--port").takeIf { it >= 0 }?.let { args[it + 1].toInt() } ?: 7712
    require(port != 7710) { "7710 is the shipping companion's port" }

    val logger = ServerLogger.STDOUT
    val cameraFlags = HarnessCameraFlags.parse(args).getOrElse { fail(it.message ?: "bad camera flags") }
    val fakeExtension = if (cameraFlags.fakeExtension) FakeCameraExtension().also { it.listen(cameraFlags.ports.extension) } else null
    val frontmost = FakeFrontmostApp()
    val relayClipboard = dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard()
    // Every OS edge is faked by default (no osascript, no input helper, no mDNS, no real clipboard), so a
    // run never triggers a macOS privacy prompt. `--real-readers` brings back the read-only system readers
    // (live keys, volume / brightness monitors, key images) of the plain dry run.
    val realReaders = "--real-readers" in args
    val edges = systemEdges(dryRun = true, logger = logger).let { real ->
        CompanionEdges(
            commandBuilder = real.commandBuilder,
            actionRunner = real.actionRunner,
            discovery = dev.youdroid.mobideck.desktop.server.companion.NoDiscovery("e2e harness: connect by address"),
            inputInjector = LoggingInputInjector(dev.youdroid.mobideck.desktop.server.fakes.RecordingInputInjector(), logger),
            actionValidator = real.actionValidator,
            platform = real.platform,
            clock = real.clock,
            logger = logger,
            responsibleApp = { null },
            imageLoader = if (realReaders) real.imageLoader else dev.youdroid.mobideck.desktop.server.images.ImageLoader.NONE,
            liveSources = if (realReaders) real.liveSources else dev.youdroid.mobideck.desktop.server.live.LiveSources.NONE,
            levelControl = if (realReaders) real.levelControl else dev.youdroid.mobideck.desktop.server.strip.NoLevelControl,
            frontmostApp = frontmost,
            // RELAY-ENDPOINT / CLIPBOARD: a fake clipboard (never the real one); downloads default to the data folder.
            clipboard = relayClipboard,
            // Phase 5: the real loopback link + MJPEG server (no camera, no prompt), on the flags' dev ports (never 7719 / 7720).
            camera = dev.youdroid.mobideck.desktop.server.camera.systemCameraEdges(dev.youdroid.mobideck.desktop.server.actions.Platform.Mac, logger, cameraFlags.ports),
        )
    }
    val companion = DesktopCompanion(ServerConfig(port = port, home = Paths.get(home)), edges)
    companion.start()
    val status = companion.status.value as? ServerStatus.Running ?: fail("did not start: ${companion.status.value}")
    println("E2E harness listening on ${status.port} (data: $home), pairing code ${companion.pairingCode.value}")

    companion.editor.reload()
    val catalog = ReferenceActionCatalog()
    val context = object : CatalogContext {
        override val platform: Platform = edges.platform
    }
    while (true) {
        val line = withContext(Dispatchers.IO) { readlnOrNull() }?.trim() ?: break
        if (line.isEmpty()) continue
        val parts = line.split(Regex("\\s+"))
        val result: Any? = when (parts[0]) {
            "add" -> when (val built = catalog.build(parts[1], ActionParams(), context)) {
                is CatalogBuild.Built -> companion.editor.apply(ProfileEdit.AddKey(parts.getOrNull(2) ?: firstPage(companion), built.key))
                is CatalogBuild.Refused -> built.message
            }
            "customtoggle" -> companion.editor.apply(
                ProfileEdit.AddKey(
                    firstPage(companion),
                    dev.youdroid.mobideck.desktop.server.editor.NewKey(
                        idBase = "toggle-lamp",
                        label = "Lamp",
                        icon = "power",
                        toggle = kotlinx.serialization.json.Json.parseToJsonElement(
                            """{"on":{"type":"openUrl","url":"https://example.com/on"},"off":{"type":"openUrl","url":"https://example.com/off"},"onLabel":"Lamp on"}""",
                        ) as kotlinx.serialization.json.JsonObject,
                    ),
                ),
            )
            "page" -> companion.editor.apply(ProfileEdit.AddPage(parts.drop(1).joinToString(" ")))
            "strip" -> companion.editor.apply(ProfileEdit.SetStrip(enabled = true, controls = parts.getOrNull(1)?.split(',')))
            "follow" -> companion.editor.apply(ProfileEdit.SetFollowApp(parts[1], parts.drop(2).joinToString(" ")))
                .also { companion.editor.apply(ProfileEdit.SetFollowApps(enabled = true)) }
            "front" -> frontmost.bringToFront(FrontmostAppInfo(parts[1], parts.getOrNull(2)))
            "applysettings" -> companion.applySettings()
            "code" -> companion.pairingCode.value
            "paused" -> ((companion.pairingPausedUntil.value ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0).let { "${(it + 999) / 1000} s" }
            "newcode" -> companion.rotatePairingCode().let { "issued (read it with code)" }
            // RELAY-ENDPOINT
            "copy" -> relayClipboard.copy(line.substringAfter(' ', "")).let { "copied" }
            "pasted" -> relayClipboard.writes.toList().joinToString(" | ") { it.toString().take(120) }.ifEmpty { "nothing" }
            "peers" -> companion.relay.peers.value.joinToString { "${it.name} (${it.id})" }.ifEmpty { "none" }
            "sendclip" -> companion.relay.sendClipboard(dev.youdroid.mobideck.desktop.server.relay.RelayTarget.of(parts.getOrNull(1) ?: "other")).toString()
            "send" -> companion.relay.sendPaths(parts.drop(1).map { Paths.get(it) }, dev.youdroid.mobideck.desktop.server.relay.RelayTarget.Other).toString()
            "transfers" -> companion.relay.transfers.value.joinToString("\n") { "${it.id} ${it.direction} ${it.name} ${it.done}/${it.total} ${it.state} ${it.status}" }.ifEmpty { "none" }
            "cancel" -> companion.relay.cancel(parts[1]).toString()
            "mkfile" -> java.nio.file.Paths.get(parts[1]).also { path ->
                java.nio.file.Files.createDirectories(path.toAbsolutePath().parent)
                java.nio.file.Files.write(path, ByteArray(parts[2].toInt()).also { java.security.SecureRandom().nextBytes(it) })
            }.let { "${parts[2]} bytes, sha256 ${sha256(it)}" }
            "sha" -> sha256(java.nio.file.Paths.get(parts[1]))
            "downloads" -> Paths.get(home, "downloads").toString()
            // CLIPBOARD
            "history" -> when (parts.getOrNull(1)) {
                "on", "off" -> companion.clipboardHistory.saveSettings(
                    dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings(enabled = parts[1] == "on", maxItems = parts.getOrNull(2)?.toInt() ?: 8),
                ).toString()
                else -> companion.clipboardHistory.state.value.let { "on=${it.settings.enabled} items=${it.items}" }
            }
            "clippage" -> companion.editor.apply(ProfileEdit.AddClipboardPage())
            "snippet" -> companion.editor.apply(ProfileEdit.SetSnippet(null, parts[1], parts.drop(2).joinToString(" ")))
            // Phase 5 (webcam)
            "ext" -> fakeExtension?.let { ext ->
                "connections=${ext.connections} open=${ext.connected} jpegs=${ext.jpegs().size} last control=${ext.controls().lastOrNull()}"
            } ?: "no fake extension (start with --fake-extension)"
            "extdemand" -> fakeExtension?.sendDemand(line.substringAfter(' ', "")).let { if (fakeExtension == null) "no fake extension" else "sent" }
            "extdrop" -> fakeExtension?.dropConnections().let { if (fakeExtension == null) "no fake extension" else "dropped" }
            "webcam" -> companion.webcam.status.value?.toString() ?: "no camera"
            "quit" -> break
            else -> "unknown command"
        }
        println("> $line -> ${result?.let { it::class.simpleName } ?: "ok"}${if (result is String) " $result" else ""}")
    }
    companion.stop()
    fakeExtension?.close()
    exitProcess(0)
}

/**
 * The harness's camera flags (phase 5): dev ports for the extension link and the MJPEG server, and
 * whether to run a [FakeCameraExtension] in-process. Refuses the shipping ports (7710 companion,
 * 7719 Camera Extension, 7720 OBS stream).
 */
internal data class HarnessCameraFlags(val ports: CameraPorts, val fakeExtension: Boolean) {
    companion object {
        const val DEFAULT_EXTENSION_PORT = 7721
        const val DEFAULT_MJPEG_PORT = 7722
        private val RESERVED = setOf(7710, CameraPorts.DEFAULT_EXTENSION_PORT, CameraPorts.DEFAULT_MJPEG_PORT)

        fun parse(args: Array<String>): Result<HarnessCameraFlags> = runCatching {
            fun port(flag: String, default: Int): Int {
                val at = args.indexOf(flag)
                if (at < 0) return default
                val value = args.getOrNull(at + 1)?.toIntOrNull() ?: throw IllegalArgumentException("$flag needs a port number")
                require(value in 1..65535) { "$flag must be 1..65535" }
                require(value !in RESERVED) { "$flag $value is reserved for the shipping app (7710 / 7719 / 7720)" }
                return value
            }
            val ports = CameraPorts(extension = port("--camera-port", DEFAULT_EXTENSION_PORT), mjpeg = port("--webcam-port", DEFAULT_MJPEG_PORT))
            require(ports.extension != ports.mjpeg) { "--camera-port and --webcam-port must differ" }
            HarnessCameraFlags(ports, fakeExtension = "--fake-extension" in args)
        }
    }
}

private fun sha256(path: java.nio.file.Path): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(path)).joinToString("") { "%02x".format(it) }

private fun firstPage(companion: DesktopCompanion): String =
    (companion.editor.deck.value as? DeckDocument.Ready)?.config?.pages?.first()?.id ?: "main"

private fun fail(message: String): Nothing {
    System.err.println("e2e-harness: $message")
    exitProcess(1)
}

/** Logs every remote-input event (the dry-run helper builds but never posts them). */
private class LoggingInputInjector(private val inner: InputInjector, private val logger: ServerLogger) : InputInjector by inner {
    override suspend fun pointer(dx: Double, dy: Double) = inner.pointer(dx, dy).also { logger.info("dry run input: pointer dx=$dx dy=$dy -> $it") }

    override suspend fun scroll(dx: Double, dy: Double) = inner.scroll(dx, dy).also { logger.info("dry run input: scroll dx=$dx dy=$dy -> $it") }

    override suspend fun click(
        button: dev.youdroid.mobideck.desktop.server.input.PointerButton,
        state: dev.youdroid.mobideck.desktop.server.input.ClickState,
    ) = inner.click(button, state).also { logger.info("dry run input: click $button $state -> $it") }

    override suspend fun typeText(text: String) = inner.typeText(text).also { logger.info("dry run input: text (${text.length} chars) -> $it") }

    override suspend fun typeKey(key: String, modifiers: List<dev.youdroid.mobideck.desktop.server.input.Modifier>) =
        inner.typeKey(key, modifiers).also { logger.info("dry run input: key $key $modifiers -> $it") }
}
