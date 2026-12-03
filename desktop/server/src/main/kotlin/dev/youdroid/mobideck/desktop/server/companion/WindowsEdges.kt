package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.DryRunActionRunner
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ProcessActionRunner
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.apps.systemInstalledApps
import dev.youdroid.mobideck.desktop.server.clipboard.SystemClipboard
import dev.youdroid.mobideck.desktop.server.discovery.windowsDiscovery
import dev.youdroid.mobideck.desktop.server.files.FilePicker
import dev.youdroid.mobideck.desktop.server.files.SystemDownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.SystemReveal
import dev.youdroid.mobideck.desktop.server.follow.ProcessFrontmostApp
import dev.youdroid.mobideck.desktop.server.images.ProcessImageLoader
import dev.youdroid.mobideck.desktop.server.input.HelperInputInjector
import dev.youdroid.mobideck.desktop.server.live.ToggleActions
import dev.youdroid.mobideck.desktop.server.live.systemLiveSources
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.strip.SystemLevelControl
import dev.youdroid.mobideck.desktop.server.windows.SystemWindowsProcess
import dev.youdroid.mobideck.desktop.server.windows.WindowsProcess
import kotlinx.coroutines.CoroutineScope

/**
 * Phase 7: the Windows OS edges, one slot per edge. [systemEdges] hands every `Platform.Windows` run
 * here, so Windows work never edits the macOS wiring (WIN-EDGES owns this file; see
 * docs/desktop-compose-plan.md "Phase 7 — division of work").
 *
 * FOUNDATION state: each slot builds what phase 1-6 already had for Windows (the shared
 * implementations branch on [Platform.Windows] inside, with the reference's `-Command` argv). WIN-EDGES
 * moves each one onto [process] / [PowerShellRunner] (`-EncodedCommand`) and ports the reference's
 * Windows test cases. Like [systemEdges], building this starts nothing: helpers and readers start on
 * first use, so it is constructed in macOS tests (with a [process] fake) without touching the OS.
 *
 * With [dryRun], key actions are built and only logged, the input helper posts nothing.
 */
fun windowsEdges(
    dryRun: Boolean,
    logger: ServerLogger,
    scope: CoroutineScope,
    filePicker: FilePicker? = null,
    /** Every PowerShell / netsh / reg process the Windows edges start (tests: `ScriptedWindowsProcess`). */
    @Suppress("UNUSED_PARAMETER") // WIN-EDGES: the readers / setters move onto it (`PowerShellRunner(process)`).
    process: WindowsProcess = SystemWindowsProcess,
): CompanionEdges {
    val platform = Platform.Windows
    val runner: ActionRunner = if (dryRun) DryRunActionRunner { logger.info(it) } else ProcessActionRunner()
    val imageLoader = ProcessImageLoader(platform)
    return CompanionEdges(
        // Key presses, media keys, typed text, openApp, meeting keys: ReferenceCommandBuilder's Windows branch.
        commandBuilder = ReferenceCommandBuilder(),
        actionRunner = runner,
        // mDNS: WIN-PACKAGING's slot (discovery/WindowsDiscovery.kt).
        discovery = windowsDiscovery(logger),
        // The reference's long-lived PowerShell SendInput helper (windows-input-helper.ps1).
        inputInjector = HelperInputInjector.create(platform, scope, dryRun = dryRun, responsibleApp = { null }, onAccessibilityBlocked = {}),
        actionValidator = ReferenceActionValidator,
        platform = platform,
        logger = logger,
        // No Accessibility grant on Windows: nothing ever blocks input, nobody to name.
        responsibleApp = { null },
        // Key pictures: file → PNG and app icons (System.Drawing) into a private temp dir.
        imageLoader = imageLoader,
        // Live keys: OSHI + the Outlook unread reader; Mute is the only built-in toggle on Windows.
        liveSources = systemLiveSources(platform, ToggleActions.of(ReferenceCommandBuilder(), runner, platform), imageLoader),
        // Volume (Core Audio) / brightness (WMI) readers and setters.
        levelControl = SystemLevelControl(platform, runner, logger::warn),
        // Foreground window → process, one long-running PowerShell loop.
        frontmostApp = ProcessFrontmostApp(platform, logger::warn).takeIf { it.supported },
        filePicker = filePicker,
        downloads = if (dryRun) null else SystemDownloadsFolder(),
        // "Show in Explorer" (explorer.exe /select,…).
        reveal = SystemReveal(platform),
        // Clipboard history: the reference's -STA PowerShell reader; relay read / write through AWT.
        clipboard = SystemClipboard.forPlatform(platform),
        // No camera on Windows (the Camera Extension is macOS only).
        camera = null,
    )
}

/** Phase 7 slot: installed apps for the action picker (Start menu shortcuts today; WIN-EDGES may add the registry). */
fun windowsInstalledApps(): InstalledAppsApi = systemInstalledApps(Platform.Windows)
