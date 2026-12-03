package dev.youdroid.mobideck.desktop.server.settings

import java.nio.file.Files
import java.nio.file.Path

/**
 * Start at login on macOS as a per-user LaunchAgent (`~/Library/LaunchAgents/<label>.plist`,
 * `RunAtLoad`) that opens the installed app bundle. The Electron app uses Electron's login-item API
 * (main.ts tray "Start at login"); this is the stand-in until phase-6 packaging decides on
 * `SMAppService`. Only offered when running from an app bundle ([forThisProcess]): a dev run from
 * Gradle or an IDE would register a `java` command line.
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
        /** Distinct from the Electron app's login item and bundle ID (`dev.youdroid.mobideck.companion`). */
        const val LABEL = "dev.youdroid.mobideck.companion.beta.login"

        private val BUNDLE_EXECUTABLE = Regex("^(.*?\\.app)/Contents/MacOS/[^/]+$")

        /** "/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta" → "/Applications/MobiDeck Beta.app"; else null. Pure. */
        fun appBundleOf(executable: String): String? = BUNDLE_EXECUTABLE.find(executable)?.groupValues?.get(1)

        /** The login item for this process: a LaunchAgent when it runs from an app bundle, else unavailable. */
        fun forThisProcess(
            userHome: Path,
            executable: String = ProcessHandle.current().info().command().orElse(""),
        ): LoginItem = appBundleOf(executable)
            ?.let { LaunchAgentLoginItem(userHome.resolve("Library/LaunchAgents/$LABEL.plist"), it) }
            ?: UnavailableLoginItem("Start at login works in the installed app, not in a development run.")
    }
}

/** Pure: the LaunchAgent property list that opens [bundle] at login. */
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
