package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.companion.systemEdges
import dev.youdroid.mobideck.desktop.server.session.ServerLogger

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

/** The companion the app runs on: the real server, in-process (no IPC), with the real OS edges. */
internal fun createCompanionApi(options: AppLaunchOptions = AppLaunchOptions.from()): CompanionApi =
    DesktopCompanion(
        config = ServerConfig(port = options.port),
        edges = systemEdges(dryRun = options.dryRun, logger = ServerLogger.STDOUT),
    )
