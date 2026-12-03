package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.windows.ProcessRequest
import dev.youdroid.mobideck.desktop.server.windows.ProcessResult
import dev.youdroid.mobideck.desktop.server.windows.SystemWindowsProcess
import dev.youdroid.mobideck.desktop.server.windows.WindowsProcess
import java.io.IOException
import kotlinx.coroutines.runBlocking

/**
 * Phase 7 WIN-PACKAGING: start at login on Windows as a value under
 * `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` (per user, no admin rights): name = the
 * channel's app name ("MobiDeck Beta"), data = `"<launcher>" --at-login` (tray only). Written with
 * `reg.exe query|add|delete` through [WindowsProcess] (argv only).
 *
 * Task Manager › Startup apps can switch a Run value off without removing it (a REG_BINARY under
 * `…\Explorer\StartupApproved\Run` whose first byte is odd): that counts as off here, and turning
 * the switch on in MobiDeck clears it.
 *
 * Blocking (the [LoginItem] contract): callers run it on the IO dispatcher.
 */
class WindowsLoginItem(
    /** The packaged launcher, e.g. `C:\Users\me\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe`. */
    private val launcher: String,
    private val channel: ReleaseChannel,
    private val process: WindowsProcess = SystemWindowsProcess,
) : LoginItem {
    private val valueName: String = channel.appName

    override fun isEnabled(): Boolean = status() == LoginItemStatus.Enabled

    override fun status(): LoginItemStatus {
        if (query(RUN_KEY, valueName) == null) return LoginItemStatus.Disabled
        val approval = query(STARTUP_APPROVED_KEY, valueName)
        return if (approval != null && disabledInTaskManager(approval)) LoginItemStatus.Disabled else LoginItemStatus.Enabled
    }

    override fun setEnabled(enabled: Boolean) {
        if (enabled) {
            run(add(RUN_KEY, valueName, runValueData(launcher)))
            // Off in Task Manager earlier: the user just asked for it again here.
            if (query(STARTUP_APPROVED_KEY, valueName) != null) run(delete(STARTUP_APPROVED_KEY, valueName))
        } else {
            if (query(RUN_KEY, valueName) != null) run(delete(RUN_KEY, valueName))
        }
    }

    /**
     * The stable switch only: the Electron app's Run value (Electron writes one named after its
     * AppUserModelID) is replaced by this app's own, so the computer starts MobiDeck once, tray
     * only. A no-op on the beta (it runs next to the Electron app) and when there is none.
     */
    override fun adoptLegacy() {
        if (channel != ReleaseChannel.Stable) return
        val legacy = LEGACY_VALUE_NAMES.filter { query(RUN_KEY, it) != null }
        if (legacy.isEmpty()) return
        setEnabled(true)
        legacy.forEach { name -> run(delete(RUN_KEY, name)) }
    }

    /** The value's data line from `reg query`, or null when it does not exist. */
    private fun query(key: String, name: String): String? {
        val result = exec(Command(REG, listOf("query", key, "/v", windowsArgument(name))))
        if (!result.ok) return null
        return result.stdout.lineSequence().map(String::trim).firstOrNull { it.startsWith("$name ") || it.startsWith("$name\t") } ?: ""
    }

    private fun run(command: Command) {
        val result = exec(command)
        if (!result.ok) throw IOException(describe(result))
    }

    private fun exec(command: Command): ProcessResult = runBlocking { process.run(ProcessRequest(command, timeoutMs = TIMEOUT_MS)) }

    companion object {
        const val REG = "reg.exe"
        const val RUN_KEY = """HKCU\Software\Microsoft\Windows\CurrentVersion\Run"""
        const val STARTUP_APPROVED_KEY = """HKCU\Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run"""

        /** The Electron app's Run value names: Electron's default AppUserModelID, and the build's appId (NSIS). */
        val LEGACY_VALUE_NAMES = listOf("electron.app.MobiDeck", "dev.youdroid.mobideck.companion")

        private const val TIMEOUT_MS = 10_000L

        /** `"<launcher>" --at-login` (quoted: the install folder has a space). Pure. */
        fun runValueData(launcher: String): String = "\"$launcher\" $AT_LOGIN_ARGUMENT"

        fun add(key: String, name: String, data: String) =
            Command(REG, listOf("add", key, "/v", windowsArgument(name), "/t", "REG_SZ", "/d", windowsArgument(data), "/f"))

        fun delete(key: String, name: String) = Command(REG, listOf("delete", key, "/v", windowsArgument(name), "/f"))

        /**
         * Pure: whether a `reg query` line of a StartupApproved value (`<name>    REG_BINARY    030000…`)
         * says "disabled in Task Manager" (first byte odd: 03 / 07; 02 / 06 = enabled).
         */
        fun disabledInTaskManager(line: String): Boolean {
            val hex = line.split(Regex("\\s+")).lastOrNull().orEmpty()
            val first = hex.take(2).toIntOrNull(HEX) ?: return false
            return first and 1 == 1
        }

        private fun describe(result: ProcessResult): String = when {
            result.notStarted -> "reg.exe could not be started"
            result.timedOut -> "reg.exe took too long"
            else -> result.stderr.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() }
                ?: "reg.exe failed (exit ${result.exitCode})"
        }

        private const val HEX = 16

        /** The login item for this process: [WindowsLoginItem] for the packaged launcher, else unavailable (a `java.exe` dev run). */
        fun forThisProcess(
            channel: ReleaseChannel,
            launcher: String? = ProcessHandle.current().info().command().orElse(null),
            process: WindowsProcess = SystemWindowsProcess,
        ): LoginItem {
            val fileName = launcher?.substringAfterLast('\\')?.substringAfterLast('/')
            return if (launcher != null && fileName.equals("${channel.appName}.exe", ignoreCase = true)) {
                WindowsLoginItem(launcher, channel, process)
            } else {
                UnavailableLoginItem(LaunchAgentLoginItem.DEV_RUN_MESSAGE)
            }
        }
    }
}

/**
 * Phase 7: one argv entry as Java's `ProcessBuilder` must receive it on Windows so the child
 * (`CommandLineToArgvW` / the MSVC runtime) gets back exactly [value]. Java wraps an entry that has a
 * space or tab in quotes, but does not escape the quotes inside it: here every `"` becomes `\"` and the
 * backslashes right before it are doubled (the MSVC rules). Text without `"` is returned unchanged.
 * Pure; tested on macOS against a decoder of the same rules.
 */
fun windowsArgument(value: String): String {
    if ('"' !in value) return value
    val out = StringBuilder()
    var backslashes = 0
    for (char in value) {
        if (char == '\\') {
            backslashes++
            continue
        }
        val pending = if (char == '"') backslashes * 2 + 1 else backslashes
        out.append("\\".repeat(pending)).append(char)
        backslashes = 0
    }
    out.append("\\".repeat(backslashes))
    return out.toString()
}
