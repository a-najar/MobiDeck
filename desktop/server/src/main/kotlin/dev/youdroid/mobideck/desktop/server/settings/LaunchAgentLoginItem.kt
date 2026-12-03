package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import java.nio.file.Files
import java.nio.file.Path

/**
 * Start at login on macOS as a per-user LaunchAgent (`~/Library/LaunchAgents/<label>.plist`,
 * `RunAtLoad`) that opens the installed app bundle with `--at-login` (tray only, no window). The
 * Electron app uses Electron's login-item API (main.ts tray "Start at login"). Phase 6: this is the
 * fallback of [SmAppServiceLoginItem] (macOS before 13, a bundle without the login helper, or a
 * registration macOS refused); [macLoginItem] picks one. Only offered when running from an app
 * bundle: a dev run from Gradle or an IDE would register a `java` command line.
 *
 * Writing the file does not load the agent (no `launchctl`): it runs at the next login, through
 * `open`, so LaunchServices never starts a second copy of a running app.
 *
 * Blocking file I/O: callers run it on the IO dispatcher.
 */
class LaunchAgentLoginItem(private val agentFile: Path, private val bundle: String) : LoginItem {
    override fun isEnabled(): Boolean = Files.isRegularFile(agentFile)

    override fun setEnabled(enabled: Boolean) {
        if (enabled) {
            Files.createDirectories(agentFile.parent)
            Files.writeString(agentFile, launchAgentPlist(agentFile.fileName.toString().removeSuffix(".plist"), bundle))
        } else {
            Files.deleteIfExists(agentFile)
        }
    }

    companion object {
        /** The beta's label ([ReleaseChannel.loginItemLabel]); distinct from the Electron app's login item and bundle ID. */
        val LABEL: String = ReleaseChannel.Beta.loginItemLabel

        private val BUNDLE_EXECUTABLE = Regex("^(.*?\\.app)/Contents/MacOS/[^/]+$")

        /** "/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta" → "/Applications/MobiDeck Beta.app"; else null. Pure. */
        fun appBundleOf(executable: String): String? = BUNDLE_EXECUTABLE.find(executable)?.groupValues?.get(1)

        /** `~/Library/LaunchAgents/<channel.loginItemLabel>.plist`. Pure. */
        fun agentFileFor(userHome: Path, channel: ReleaseChannel): Path =
            userHome.resolve("Library/LaunchAgents/${channel.loginItemLabel}.plist")

        /** The login item for this process: a LaunchAgent when it runs from an app bundle, else unavailable. */
        fun forThisProcess(
            userHome: Path,
            executable: String = ProcessHandle.current().info().command().orElse(""),
            channel: ReleaseChannel = ReleaseChannel.DEFAULT,
        ): LoginItem = appBundleOf(executable)
            ?.let { LaunchAgentLoginItem(agentFileFor(userHome, channel), it) }
            ?: UnavailableLoginItem(DEV_RUN_MESSAGE)

        const val DEV_RUN_MESSAGE = "Start at login works in the installed app, not in a development run."
    }
}

/** The argument the login item starts the app with: tray only (`AppLaunch.AT_LOGIN_FLAG` in :desktopApp). */
const val AT_LOGIN_ARGUMENT = "--at-login"

/** Pure: the LaunchAgent property list that opens [bundle] at login, tray only ([AT_LOGIN_ARGUMENT]). */
fun launchAgentPlist(label: String, bundle: String): String = """
    |<?xml version="1.0" encoding="UTF-8"?>
    |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
    |<plist version="1.0">
    |<dict>
    |  <key>Label</key>
    |  <string>${xmlEscape(label)}</string>
    |  <key>ProgramArguments</key>
    |  <array>
    |    <string>/usr/bin/open</string>
    |    <string>-a</string>
    |    <string>${xmlEscape(bundle)}</string>
    |    <string>--args</string>
    |    <string>$AT_LOGIN_ARGUMENT</string>
    |  </array>
    |  <key>RunAtLoad</key>
    |  <true/>
    |  <key>ProcessType</key>
    |  <string>Interactive</string>
    |</dict>
    |</plist>
    |
""".trimMargin()

private fun xmlEscape(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

/** Never enabled; refuses to change with [message] (user-facing). */
class UnavailableLoginItem(private val message: String) : LoginItem {
    override fun isEnabled(): Boolean = false

    override fun setEnabled(enabled: Boolean) = throw UnsupportedOperationException(message)

    override fun status(): LoginItemStatus = LoginItemStatus.Unavailable(message)
}
