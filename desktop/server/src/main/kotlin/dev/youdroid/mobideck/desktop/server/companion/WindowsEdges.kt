package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.DryRunActionRunner
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ProcessActionRunner
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.apps.DiscoveryFs
import dev.youdroid.mobideck.desktop.server.apps.FileDiscoveryFs
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.clipboard.AwtClipboard
import dev.youdroid.mobideck.desktop.server.clipboard.Clipboard
import dev.youdroid.mobideck.desktop.server.discovery.windowsDiscovery
import dev.youdroid.mobideck.desktop.server.files.FilePicker
import dev.youdroid.mobideck.desktop.server.files.SystemDownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.SystemReveal
import dev.youdroid.mobideck.desktop.server.follow.ProcessFrontmostApp
import dev.youdroid.mobideck.desktop.server.images.ProcessImageLoader
import dev.youdroid.mobideck.desktop.server.input.HelperInputBackend
import dev.youdroid.mobideck.desktop.server.input.HelperInputInjector
import dev.youdroid.mobideck.desktop.server.input.HelperSpawner
import dev.youdroid.mobideck.desktop.server.input.SystemHelperSpawner
import dev.youdroid.mobideck.desktop.server.live.ToggleActions
import dev.youdroid.mobideck.desktop.server.live.systemLiveSources
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.strip.LineSpawner
import dev.youdroid.mobideck.desktop.server.strip.RestartTimer
import dev.youdroid.mobideck.desktop.server.strip.SystemLevelControl
import dev.youdroid.mobideck.desktop.server.strip.SystemLineSpawner
import dev.youdroid.mobideck.desktop.server.strip.SystemRestartTimer
import dev.youdroid.mobideck.desktop.server.windows.SystemWindowsProcess
import dev.youdroid.mobideck.desktop.server.windows.WindowsClipboardReader
import dev.youdroid.mobideck.desktop.server.windows.WindowsOutputRunner
import dev.youdroid.mobideck.desktop.server.windows.WindowsProcess
import dev.youdroid.mobideck.desktop.server.windows.WindowsProcessLauncher
import dev.youdroid.mobideck.desktop.server.windows.windowsInstalledAppsCatalog
import kotlinx.coroutines.CoroutineScope

/**
 * Phase 7: the Windows OS edges, one slot per edge. [systemEdges] hands every `Platform.Windows` run
 * here, so Windows work never edits the macOS wiring (docs/desktop-compose-plan.md "Phase 7").
 *
 * Every PowerShell script is a reference constant (`windows/WindowsScripts.kt`) started as
 * `-EncodedCommand` ([dev.youdroid.mobideck.desktop.server.windows.PowerShell]). Short processes
 * (key actions, media keys, typed text, openApp, meeting keys, volume / brightness setters, key
 * pictures, the Outlook unread reader, each clipboard-history poll) all go through [process]; the
 * long-running ones (the SendInput helper, the volume / brightness monitor, the foreground-app
 * watcher) through [helpers] / [lines], which restart them with backoff. Like [systemEdges], building
 * this starts nothing: tests construct it on macOS with fakes for every process seam.
 *
 * With [dryRun], key actions and slider values are built and only logged, and the input helper builds
 * every event and posts none (`MD_INPUT_DRY_RUN`). The readers (levels, foreground app, clipboard,
 * pictures) only read, so they stay on, as on macOS.
 */
fun windowsEdges(
    dryRun: Boolean,
    logger: ServerLogger,
    scope: CoroutineScope,
    filePicker: FilePicker? = null,
    /** Every short PowerShell / rundll32 process the Windows edges start (tests: `ScriptedWindowsProcess`). */
    process: WindowsProcess = SystemWindowsProcess,
    /** The remote-input helper's process (tests: `FakeHelperSpawner`). */
    helpers: HelperSpawner = SystemHelperSpawner,
    /** The level monitor and the foreground-app watcher (tests: `FakeLineSpawner`). */
    lines: LineSpawner = SystemLineSpawner,
    restartTimer: RestartTimer = SystemRestartTimer,
    /** The relay's whole-content clipboard (AWT); history polling never uses it (it can't see concealed copies). */
    transferClipboard: () -> Clipboard = { AwtClipboard() },
): CompanionEdges {
    val platform = Platform.Windows
    val launcher = WindowsProcessLauncher(process)
    val runner: ActionRunner = if (dryRun) DryRunActionRunner { logger.info(it) } else ProcessActionRunner(launcher = launcher)
    val imageLoader = ProcessImageLoader(platform, launcher)
    return CompanionEdges(
        // Key presses, media keys, typed text, openApp, meeting keys: windows/WindowsKeys.kt via the shared builder.
        commandBuilder = ReferenceCommandBuilder(),
        actionRunner = runner,
        // mDNS: WIN-PACKAGING's slot (discovery/WindowsDiscovery.kt).
        discovery = windowsDiscovery(logger),
        // The reference's long-lived PowerShell SendInput helper (windows/WindowsInput.kt), started on the first event.
        inputInjector = HelperInputInjector(
            HelperInputBackend(platform, helpers, dryRun = dryRun),
            scope,
            responsibleApp = { null },
        ),
        actionValidator = ReferenceActionValidator,
        platform = platform,
        logger = logger,
        // No Accessibility grant on Windows: nothing ever blocks input, nobody to name.
        responsibleApp = { null },
        // Key pictures: file → PNG and app icons (System.Drawing) into a private temp dir (windows/WindowsIcons.kt).
        imageLoader = imageLoader,
        // Live keys: OSHI + the Outlook unread reader; Mute is the only built-in toggle on Windows.
        liveSources = systemLiveSources(
            platform,
            ToggleActions.of(ReferenceCommandBuilder(), runner, platform),
            imageLoader,
            run = WindowsOutputRunner(process),
        ),
        // Volume (Core Audio) / brightness (WMI) monitor and setters (windows/WindowsLevels.kt).
        levelControl = SystemLevelControl(platform, runner, logger::warn, spawner = lines, timer = restartTimer),
        // Foreground window → process, one long-running PowerShell loop (windows/WindowsFrontmost.kt).
        frontmostApp = ProcessFrontmostApp(platform, logger::warn, spawner = lines, timer = restartTimer),
        filePicker = filePicker,
        downloads = if (dryRun) null else SystemDownloadsFolder(),
        // "Show in Explorer" (explorer.exe /select,…).
        reveal = SystemReveal(platform),
        // Clipboard history: the reference's -STA PowerShell reader per poll; relay read / write through AWT.
        clipboard = WindowsClipboardReader.clipboard(process, transferClipboard()),
        // No camera on Windows (the Camera Extension is macOS only).
        camera = null,
    )
}

/**
 * Installed apps for the action picker on Windows: Start menu shortcuts of all users
 * (`%ProgramData%`) and this user (`%APPDATA%`), as the reference (installed-apps.ts
 * `discoverWindowsApps`; it reads no registry). See windows/WindowsApps.kt.
 */
fun windowsInstalledApps(
    env: (String) -> String? = System::getenv,
    fs: DiscoveryFs = FileDiscoveryFs,
): InstalledAppsApi = windowsInstalledAppsCatalog(env, fs)
