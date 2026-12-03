package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.DryRunActionRunner
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ProcessActionRunner
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.ResponsibleApp
import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.discovery.JmDnsDiscovery
import dev.youdroid.mobideck.desktop.server.input.HelperInputInjector
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import dev.youdroid.mobideck.desktop.server.actions.ActionValidator as ReferenceValidation

/**
 * The profile loader's [ActionValidator] backed by the full validate.ts port in `actions/`
 * (whitelists, URL rules, multi limits). The original JSON is kept as the result: the
 * [ReferenceCommandBuilder] re-validates and normalises it at press time.
 */
object ReferenceActionValidator : ActionValidator {
    override fun validate(action: JsonElement, path: String, errors: MutableList<ValidationError>): JsonObject? {
        val found = mutableListOf<dev.youdroid.mobideck.desktop.server.actions.ValidationError>()
        val valid = ReferenceValidation.validate(action, path, found)
        found.forEach { errors += ValidationError(it.path, it.message) }
        return if (valid != null && found.isEmpty()) action as? JsonObject else null
    }
}

/**
 * The real OS edges: JmDNS advertising, the reference command builder, process execution and the
 * remote-input helper. With [dryRun], key actions are built but only logged and the input helper
 * builds events without posting them (`MD_INPUT_DRY_RUN`). Nothing touches the OS until the
 * companion starts (discovery) or a phone sends a press / input (lazy helper).
 */
fun systemEdges(
    dryRun: Boolean,
    logger: ServerLogger,
    platform: Platform = Platform.current(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** RELAY-ENDPOINT: the desktop app's native picker for `sendFiles` keys; none headless ("needs the MobiDeck app"). */
    filePicker: dev.youdroid.mobideck.desktop.server.files.FilePicker? = null,
): CompanionEdges {
    // Phase 7: Windows has its own edge factory (WindowsEdges.kt), so Windows work never edits the lines below.
    if (platform == Platform.Windows) return windowsEdges(dryRun = dryRun, logger = logger, scope = scope, filePicker = filePicker)
    // D6: detected once, on first use (DesktopCompanion.start asks first, on the IO dispatcher).
    val detected = lazy { if (dryRun) null else ResponsibleApp.detect(platform) }
    val responsibleApp: () -> String? = { detected.value }
    val accessibilityBlocked = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val runner: ActionRunner = if (dryRun) DryRunActionRunner { logger.info(it) } else ProcessActionRunner(responsibleApp)
    return CompanionEdges(
        commandBuilder = ReferenceCommandBuilder(),
        actionRunner = runner,
        discovery = JmDnsDiscovery(platform = platform, onWarning = logger::warn),
        // No helper on unsupported platforms, so pointer / keyboard are never advertised there.
        inputInjector = if (platform == Platform.Unsupported) null else HelperInputInjector.create(
            platform,
            scope,
            dryRun = dryRun,
            responsibleApp = responsibleApp,
            onAccessibilityBlocked = { accessibilityBlocked.tryEmit(Unit) },
        ),
        actionValidator = ReferenceActionValidator,
        platform = platform,
        logger = logger,
        accessibilityBlocked = accessibilityBlocked,
        responsibleApp = responsibleApp,
        // Read-only (sips / osascript / PowerShell write into a private temp dir), so also on in a dry run.
        imageLoader = dev.youdroid.mobideck.desktop.server.images.ProcessImageLoader(platform),
        // KEYSTATE-LIVE: OSHI + the reference's read-only scripts; nothing runs until a phone shows a live key.
        liveSources = dev.youdroid.mobideck.desktop.server.live.systemLiveSources(platform, dev.youdroid.mobideck.desktop.server.live.ToggleActions.of(ReferenceCommandBuilder(), runner, platform), dev.youdroid.mobideck.desktop.server.images.ProcessImageLoader(platform)),
        // STRIP-FOLLOW: the monitors are read-only (also in a dry run); the setters go through `runner` (logged in a dry run).
        levelControl = dev.youdroid.mobideck.desktop.server.strip.SystemLevelControl(platform, runner, logger::warn),
        frontmostApp = dev.youdroid.mobideck.desktop.server.follow.ProcessFrontmostApp(platform, logger::warn).takeIf { it.supported },
        // RELAY-ENDPOINT: received files go to ~/Downloads/MobiDeck (settings may move it); a dry run keeps them in the data folder.
        filePicker = filePicker,
        downloads = if (dryRun) null else dev.youdroid.mobideck.desktop.server.files.SystemDownloadsFolder(),
        reveal = dev.youdroid.mobideck.desktop.server.files.SystemReveal(platform),
        // CLIPBOARD: read only while history is on and a phone is connected, or for `{clipboard}` / the relay (also in a dry run).
        clipboard = dev.youdroid.mobideck.desktop.server.clipboard.SystemClipboard.forPlatform(platform),
        // CAMERA-IO: macOS only (also in a dry run); extension link (7719) + MJPEG for OBS (7720), started by the companion.
        camera = dev.youdroid.mobideck.desktop.server.camera.systemCameraEdges(platform, logger),
    )
}

/**
 * `--no-os` (phase 6 INTEGRATION): the headless companion with every OS edge off, for checking a
 * packaged bundle against a real phone without any macOS privacy prompt. Key actions are built by the
 * real builder and only logged (as `--dry-run`); no mDNS (the Local Network prompt; connect by
 * address or pairing link), no input helper (Accessibility), no clipboard, icon / live / level /
 * frontmost-app readers (osascript, Automation), no camera link, no Finder reveal; received files
 * stay in the data folder.
 */
fun isolatedEdges(logger: ServerLogger, platform: Platform = Platform.current()): CompanionEdges = CompanionEdges(
    commandBuilder = ReferenceCommandBuilder(),
    actionRunner = DryRunActionRunner { logger.info(it) },
    discovery = NoDiscovery("--no-os: mDNS off; connect by address or pairing link"),
    actionValidator = ReferenceActionValidator,
    platform = platform,
    logger = logger,
)
