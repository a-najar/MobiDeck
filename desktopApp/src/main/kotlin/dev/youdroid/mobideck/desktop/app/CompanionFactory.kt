package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.apps.systemInstalledApps
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.companion.systemEdges
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryRules
import dev.youdroid.mobideck.desktop.server.discovery.SystemNetworkInterfaces
import dev.youdroid.mobideck.desktop.server.pairing.qr.QrCodeEncoder
import dev.youdroid.mobideck.desktop.server.migration.FileMigrationNotes
import dev.youdroid.mobideck.desktop.server.settings.MacAccessibilityPermission
import dev.youdroid.mobideck.desktop.server.settings.macLoginItem
import dev.youdroid.mobideck.desktop.server.settings.UnknownAccessibility
import dev.youdroid.mobideck.desktop.server.settings.UnsupportedLoginItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Paths
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.settings.StoreSettingsApi

/** How the app's in-process companion runs, read from the environment (pure, tested). */
internal data class AppLaunchOptions(val port: Int, val dryRun: Boolean) {
    companion object {
        /**
         * `MOBIDECK_PORT` (default [defaultPort]: the release channel's — [ServerConfig.DEV_PORT] for the
         * beta while the Electron app owns 7710) and `MOBIDECK_DRY_RUN=1` (log key actions instead of
         * running them; for development).
         */
        fun from(defaultPort: Int = ServerConfig.DEV_PORT, env: (String) -> String? = System::getenv): AppLaunchOptions = AppLaunchOptions(
            port = env("MOBIDECK_PORT")?.trim()?.toIntOrNull()?.takeIf { it in 1..MAX_PORT } ?: defaultPort,
            dryRun = env("MOBIDECK_DRY_RUN")?.trim() == "1",
        )

        private const val MAX_PORT = 65535
    }
}

/**
 * The real services: the companion server in-process with the real OS edges, and the editor,
 * settings, profiles, images and catalogue over the same data folder. Nothing here touches the disk
 * or walks processes: that happens on the first `start` / `load`, off the UI thread (D6).

 */
internal fun createAppServices(options: AppLaunchOptions = AppLaunchOptions.from(), build: BuildInfo = BuildInfo.DEV): AppServices {
    val config = ServerConfig(port = options.port)
    val picker = dev.youdroid.mobideck.desktop.app.files.AwtFilePicker() // RELAY-ENDPOINT
    val edges = systemEdges(dryRun = options.dryRun, logger = ServerLogger.STDOUT, filePicker = picker)
    val companion = DesktopCompanion(config = config, edges = edges)
    // WIN-PACKAGING: the packaged launcher (`…\MobiDeck Beta.exe`) the firewall rule is limited to; null on macOS and in dev runs.
    val windowsProgram = if (edges.platform == Platform.Windows) {
        dev.youdroid.mobideck.desktop.server.firewall.WindowsFirewall.packagedProgram(ProcessHandle.current().info().command().orElse(null), build.channel)
    } else {
        null
    }
    return AppServices(
        companion = companion,
        editor = companion.editor,
        catalog = ReferenceActionCatalog(),
        apps = if (edges.platform == Platform.Windows) dev.youdroid.mobideck.desktop.server.companion.windowsInstalledApps() else systemInstalledApps(edges.platform), // phase 7 WIN-EDGES
        images = companion.images,
        settings = StoreSettingsApi(
            companion.settingsStore,
            edges.platform,
            permission = if (edges.platform == Platform.Mac) MacAccessibilityPermission() else UnknownAccessibility,
            // LOGIN-SWITCH (phase 6): SMAppService through the bundled helper, LaunchAgent fallback, per channel.
            loginItem = when (edges.platform) {
                Platform.Mac -> macLoginItem(userHome(), build.channel)
                Platform.Windows -> dev.youdroid.mobideck.desktop.server.settings.WindowsLoginItem.forThisProcess(build.channel) // phase 7 WIN-PACKAGING: HKCU\…\Run with --at-login
                Platform.Unsupported -> UnsupportedLoginItem
            },
            responsibleApp = edges.responsibleApp,
            onRemoteInputChanged = companion::applySettings,
        ),
        profiles = companion.profiles,
        qr = QrCodeEncoder,
        platform = edges.platform,
        lanAddresses = ::lanIPv4Addresses,
        accessibilityBlocks = companion.accessibilityBlocks,
        strip = companion.strip,
        // RELAY-ENDPOINT
        relay = companion.relay,
        filePicker = picker,
        clipboardHistory = companion.clipboardHistory, // CLIPBOARD (phase 4)
        webcam = companion.webcam, // phase 5 (CAMERA-CORE implements it, WEBCAM-UI shows it)
        build = build, // phase 6 FOUNDATION
        systemExtension = dev.youdroid.mobideck.desktop.server.camera.CameraSystemExtension.activatorFor(edges.platform, build.channel.appName), // SIGNING-EXTENSION
        migration = FileMigrationNotes(config.home), // phase 6 LOGIN-SWITCH
        // phase 7 WIN-PACKAGING: Windows Defender Firewall for the packaged launcher; none on macOS / dev runs.
        firewall = dev.youdroid.mobideck.desktop.server.firewall.firewallFor(edges.platform == Platform.Windows, windowsProgram),
        firewallRule = windowsProgram?.let { dev.youdroid.mobideck.desktop.server.firewall.FirewallRule.forChannel(build.channel, options.port, it) },
        firewallPrompts = dev.youdroid.mobideck.desktop.app.firewall.FileFirewallPrompts(config.home),
        copyText = { text -> edges.clipboard.write(dev.youdroid.mobideck.desktop.server.clipboard.ClipContent.Text(text)) == dev.youdroid.mobideck.desktop.server.clipboard.ClipboardWrite.Written },
    )
}

private fun userHome() = Paths.get(System.getProperty("user.home"))

/** The addresses the mDNS advertiser would use (LAN IPv4, no VPN / virtual adapters), read on IO. */
private suspend fun lanIPv4Addresses(): List<String> = withContext(Dispatchers.IO) {
    DiscoveryRules.advertisedIPv4Addresses(SystemNetworkInterfaces.candidates()).map { it.address }.distinct()
}
