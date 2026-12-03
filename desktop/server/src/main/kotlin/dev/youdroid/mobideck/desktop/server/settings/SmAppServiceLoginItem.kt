package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

// Phase 6 LOGIN-SWITCH: start at login through ServiceManagement (macOS 13+). The JVM cannot call
// SMAppService itself, so the bundle carries a tiny Swift CLI (desktopApp/packaging/macos/helpers/
// LoginItemHelper, embedded by scripts/mac/embed-login-helper.sh into Contents/MacOS/). It registers
// the LaunchAgent plist the same script puts in Contents/Library/LaunchAgents/<label>.plist with
// `SMAppService.agent(plistName:)` — not `.mainApp`, because `.mainApp` launches the app without
// arguments and the login launch must carry `--at-login` (tray only). The agent's program is the helper
// (`launch --at-login`), which opens the app through LaunchServices and exits: were the job the app
// itself, unregistering it (the toggle off) would terminate the running app.
//
// Stable channel only: the Electron app registered "open at login" as `SMAppService.mainApp` under the
// same bundle ID. [SmAppServiceLoginItem.adoptLegacy] replaces it with the agent, the toggle removes it,
// and the row counts it as on (it does start the app at login).

/** The helper's file name inside `<app>/Contents/MacOS/` (scripts/mac/embed-login-helper.sh). */
const val LOGIN_HELPER_NAME = "mobideck-login-helper"

/** OS edge: one run of the login helper. Blocking (a short process); callers are on the IO dispatcher. */
fun interface LoginHelper {
    fun run(args: List<String>): LoginHelperResult
}

/** The helper's exit code, standard output and standard error (trimmed). */
data class LoginHelperResult(val exitCode: Int, val output: String = "", val error: String = "") {
    val ok: Boolean get() = exitCode == 0
}

/**
 * `SMAppService.Status` as the helper prints it for `status <plist>`: `enabled`, `notRegistered`,
 * `requiresApproval`, `notFound`.
 */
enum class AgentServiceStatus(val word: String) {
    Enabled("enabled"),
    NotRegistered("notRegistered"),
    RequiresApproval("requiresApproval"),
    NotFound("notFound"),
    ;

    companion object {
        /** Pure: the last non-blank line of the helper's output; null when it is none of the words. */
        fun parse(output: String): AgentServiceStatus? =
            output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.let { line -> entries.firstOrNull { it.word == line } }
    }
}

/**
 * [LoginItem] over `SMAppService.agent(plistName:)` through [helper], with [fallback] (the
 * per-user LaunchAgent) for when macOS refuses the registration (e.g. an ad-hoc signed build).
 *
 * - Enabling registers the agent; on success a fallback LaunchAgent left from before is removed (one
 *   login launch, not two). If the registration fails, the fallback is enabled instead; with no
 *   fallback the failure is an [IOException].
 * - Disabling unregisters the agent and always removes the fallback too.
 * - [status]: the agent's state; `requiresApproval` (the user switched it off in System Settings ›
 *   Login Items, or has yet to allow it) → [LoginItemStatus.RequiresApproval]; not registered → the
 *   fallback's state.
 */
class SmAppServiceLoginItem(
    private val helper: LoginHelper,
    /** `<label>.plist` in `Contents/Library/LaunchAgents/`. */
    private val plistName: String,
    private val fallback: LoginItem? = null,
    /** Stable channel: an Electron-era `SMAppService.mainApp` item may exist under this bundle ID. */
    private val legacyMainApp: Boolean = false,
) : LoginItem {
    override fun isEnabled(): Boolean = status().isOn()

    override fun status(): LoginItemStatus {
        val result = helper.run(listOf(STATUS, plistName))
        val agent = when (if (result.ok) AgentServiceStatus.parse(result.output) else null) {
            AgentServiceStatus.Enabled -> LoginItemStatus.Enabled
            AgentServiceStatus.RequiresApproval -> LoginItemStatus.RequiresApproval
            AgentServiceStatus.NotRegistered -> fallback?.status() ?: LoginItemStatus.Disabled
            AgentServiceStatus.NotFound -> fallback?.status() ?: LoginItemStatus.Unavailable(MISSING_AGENT)
            null -> fallback?.status() ?: LoginItemStatus.Unavailable(describe(result))
        }
        return if (!agent.isOn() && legacyEnabled()) LoginItemStatus.Enabled else agent
    }

    override fun adoptLegacy() {
        if (legacyEnabled()) enable()
    }

    override fun setEnabled(enabled: Boolean) = if (enabled) enable() else disable()

    override fun openApprovalSettings() {
        val result = helper.run(listOf(OPEN_SETTINGS))
        if (!result.ok) throw IOException(describe(result))
    }

    private fun enable() {
        val result = helper.run(listOf(REGISTER, plistName))
        when {
            result.ok -> fallback?.let { runCatching { it.setEnabled(false) } }
            fallback != null -> fallback.setEnabled(true)
            else -> throw IOException(describe(result))
        }
        // One login launch, ours (tray only): the Electron-era item goes once the agent or fallback is on.
        removeLegacy()
    }

    private fun disable() {
        val result = helper.run(listOf(UNREGISTER, plistName))
        fallback?.setEnabled(false)
        val legacy = removeLegacy()
        if (!result.ok) throw IOException(describe(result))
        if (legacy?.ok == false) throw IOException(describe(legacy))
    }

    private fun legacyEnabled(): Boolean = legacyMainApp &&
        helper.run(listOf(LEGACY_STATUS)).let { it.ok && AgentServiceStatus.parse(it.output) == AgentServiceStatus.Enabled }

    private fun removeLegacy(): LoginHelperResult? = if (legacyMainApp) helper.run(listOf(LEGACY_UNREGISTER)) else null

    private fun LoginItemStatus.isOn() = this == LoginItemStatus.Enabled || this == LoginItemStatus.RequiresApproval

    companion object {
        const val STATUS = "status"
        const val REGISTER = "register"
        const val UNREGISTER = "unregister"
        const val OPEN_SETTINGS = "open-settings"
        const val LEGACY_STATUS = "legacy-status"
        const val LEGACY_UNREGISTER = "legacy-unregister"

        const val MISSING_AGENT = "The login item is missing from the app. Reinstall MobiDeck to use start at login."

        /** Pure: a user-facing reason from a failed helper run. */
        fun describe(result: LoginHelperResult): String =
            result.error.ifBlank { result.output }.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                ?: "the login helper exited with code ${result.exitCode}"
    }
}

/** Runs the bundled helper [executable]; a run over [timeoutMs] is killed and reported as failed. */
class ProcessLoginHelper(private val executable: Path, private val timeoutMs: Long = TIMEOUT_MS) : LoginHelper {
    override fun run(args: List<String>): LoginHelperResult {
        val process = try {
            ProcessBuilder(listOf(executable.toString()) + args).redirectErrorStream(false).start()
        } catch (e: IOException) {
            return LoginHelperResult(-1, error = "Cannot run the login helper: ${e.message}")
        }
        process.outputStream.close()
        // The helper prints a line or two (far below a pipe's buffer): wait first, so a hung helper can't block a read.
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return LoginHelperResult(-1, error = "The login helper did not answer in time.")
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val error = process.errorStream.bufferedReader().use { it.readText() }
        return LoginHelperResult(process.exitValue(), output.trim(), error.trim())
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}

/** Pure: the major version of `os.version` ("13.4.1" → 13, "26.0" → 26); 0 when unreadable. */
fun macOsMajor(osVersion: String?): Int = osVersion?.trim()?.substringBefore('.')?.toIntOrNull() ?: 0

/** First macOS with `SMAppService`. */
const val SM_APP_SERVICE_MIN_MACOS = 13

/**
 * The macOS login item for the app at [executable] (factory; reads only the bundle's structure):
 * - not inside an `.app` (a development run) → [UnavailableLoginItem];
 * - macOS 13+ and the bundle carries the helper and its agent plist → [SmAppServiceLoginItem]
 *   with the per-user LaunchAgent as fallback (the stable channel also adopts the Electron app's
 *   `.mainApp` login item);
 * - otherwise the per-user [LaunchAgentLoginItem] alone.
 */
fun macLoginItem(
    userHome: Path,
    channel: ReleaseChannel,
    executable: String = ProcessHandle.current().info().command().orElse(""),
    osVersion: String? = System.getProperty("os.version"),
    helperAt: (Path) -> LoginHelper = { ProcessLoginHelper(it) },
): LoginItem {
    val bundle = LaunchAgentLoginItem.appBundleOf(executable) ?: return UnavailableLoginItem(LaunchAgentLoginItem.DEV_RUN_MESSAGE)
    val launchAgent = LaunchAgentLoginItem.forChannel(userHome, channel, bundle)
    val contents = Paths.get(bundle, "Contents")
    val helper = contents.resolve("MacOS").resolve(LOGIN_HELPER_NAME)
    val plistName = "${channel.loginItemLabel}.plist"
    val bundled = Files.isExecutable(helper) && Files.isRegularFile(contents.resolve("Library/LaunchAgents").resolve(plistName))
    return if (bundled && macOsMajor(osVersion) >= SM_APP_SERVICE_MIN_MACOS) {
        SmAppServiceLoginItem(helperAt(helper), plistName, fallback = launchAgent, legacyMainApp = channel == ReleaseChannel.Stable)
    } else {
        launchAgent
    }
}
