package dev.youdroid.mobideck.desktop.server

import java.nio.file.Path
import java.nio.file.Paths

/**
 * Where and how the companion runs.
 *
 * [home] is the data folder: `$MOBIDECK_HOME`, else `~/.mobideck` — the same folder and files as
 * the Electron companion, so the two builds can alternate during the beta. Tests and `gradle run`
 * always set `MOBIDECK_HOME` to a temp/build folder.
 */
data class ServerConfig(
    val port: Int = DEV_PORT,
    val home: Path = defaultHome(),
    /** Interface to bind; the protocol is LAN-only, so all interfaces by default. */
    val host: String = "0.0.0.0",
) {
    init {
        require(port in 1..MAX_PORT) { "port must be 1..$MAX_PORT, was $port" }
    }

    companion object {
        /**
         * Default port of the Kotlin companion while the Electron one (7710, PROTOCOL.md's default)
         * is still the shipping app. Switches to 7710 at the switch-over (phase 6).
         */
        const val DEV_PORT = 7711

        /** PROTOCOL.md's default port: the Electron app's today, the stable channel's after the switch ([ReleaseChannel.Stable]). */
        const val PROTOCOL_PORT = 7710
        private const val MAX_PORT = 65535

        fun defaultHome(env: (String) -> String? = System::getenv, userHome: String = System.getProperty("user.home")): Path =
            env("MOBIDECK_HOME")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) } ?: Paths.get(userHome, ".mobideck")
    }
}
