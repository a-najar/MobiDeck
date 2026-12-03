package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.apps.systemInstalledApps
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.companion.systemEdges
import dev.youdroid.mobideck.desktop.server.images.NoImages
import dev.youdroid.mobideck.desktop.server.images.SourceContext
import dev.youdroid.mobideck.desktop.server.pairing.NoQrEncoder
import dev.youdroid.mobideck.desktop.server.profiles.SingleDeckProfiles
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.settings.StoreSettingsApi
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import java.nio.file.Paths

/** How the app's in-process companion runs, read from the environment (pure, tested). */
internal data class AppLaunchOptions(val port: Int, val dryRun: Boolean) {
    companion object {
        /**
         * `MOBIDECK_PORT` (default [ServerConfig.DEV_PORT] while the Electron app owns 7710) and
         * `MOBIDECK_DRY_RUN=1` (log key actions instead of running them; for development).
         */
        fun from(env: (String) -> String? = System::getenv): AppLaunchOptions = AppLaunchOptions(
            port = env("MOBIDECK_PORT")?.trim()?.toIntOrNull()?.takeIf { it in 1..MAX_PORT } ?: ServerConfig.DEV_PORT,
            dryRun = env("MOBIDECK_DRY_RUN")?.trim() == "1",
        )

        private const val MAX_PORT = 65535
    }
}

/**
 * The real services: the companion server in-process with the real OS edges, and the editor,
 * settings, profiles, images and catalogue over the same data folder. Nothing here touches the disk
 * or walks processes: that happens on the first `start` / `load`, off the UI thread (D6).
 *
 * Shared file (phase 2): each agent replaces only its own stand-in line (StarterActionCatalog /
 * NoInstalledApps → ACTIONS; NoImages / SingleDeckProfiles → PROFILES-IMAGES; NoQrEncoder and the
 * StoreSettingsApi edges → SETTINGS).
 */
internal fun createAppServices(options: AppLaunchOptions = AppLaunchOptions.from()): AppServices {
    val config = ServerConfig(port = options.port)
    val edges = systemEdges(dryRun = options.dryRun, logger = ServerLogger.STDOUT)
    val companion = DesktopCompanion(config = config, edges = edges)
    return AppServices(
        companion = companion,
        editor = companion.editor,
        catalog = ReferenceActionCatalog(),
        apps = systemInstalledApps(edges.platform),
        images = NoImages(SourceContext(edges.platform, config.home, Paths.get(System.getProperty("user.home")))),
        settings = StoreSettingsApi(FileSettingsStore(config.home), edges.platform, responsibleApp = edges.responsibleApp),
        profiles = SingleDeckProfiles(),
        qr = NoQrEncoder,
        platform = edges.platform,
    )
}
