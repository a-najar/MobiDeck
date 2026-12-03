package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.settings.LaunchAgentLoginItem
import dev.youdroid.mobideck.desktop.server.settings.ShortCommand
import dev.youdroid.mobideck.desktop.server.settings.SystemShortCommand
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Phase 6 SIGNING-EXTENSION: the real [SystemExtensionActivator] of the packaged macOS app. It runs the
// bundled helper `Contents/MacOS/mobideck-sysext` (desktopApp/packaging/macos/helpers/SystemExtensionHelper,
// a one-shot port of mac-camera/MobiDeckCamera/ExtensionManager.swift) and maps its one-line JSON answer
// to a [SystemExtensionStatus]. The helper submits nothing unless its own signature can (a team and
// the system-extension entitlement); an ad-hoc build answers "unsupported" and the card says why.

/** The extension's identity: kept from the Electron era (mac-camera/, team 9647KTC422); see docs/desktop-compose-plan.md. */
object CameraSystemExtension {
    const val IDENTIFIER = "dev.youdroid.mobideck.camera.extension"
    const val HELPER = "mobideck-sysext"

    /** System Settings › General › Login Items & Extensions (camera extensions are approved there). */
    const val APPROVAL_SETTINGS_URL = "x-apple.systempreferences:com.apple.LoginItems-Settings.extension"

    /** Where the bundle carries the helper and the extension (scripts/mac/embed-camera-extension.sh). */
    fun helperIn(app: Path): Path = app.resolve("Contents/MacOS/$HELPER")

    fun extensionIn(app: Path): Path = app.resolve("Contents/Library/SystemExtensions/$IDENTIFIER.systemextension")

    /**
     * The activator for this process: the real one only on macOS, in an app bundle that carries both
     * the helper and the extension; otherwise [NoSystemExtensionActivator] with the reason. Pure apart
     * from [exists].
     */
    fun activatorFor(
        platform: Platform,
        appName: String,
        executable: String = ProcessHandle.current().info().command().orElse(""),
        exists: (Path) -> Boolean = Files::exists,
    ): SystemExtensionActivator {
        if (platform != Platform.Mac) return NoSystemExtensionActivator("The MobiDeck Camera extension is for macOS.")
        val app = LaunchAgentLoginItem.appBundleOf(executable)?.let { Paths.get(it) } ?: return NoSystemExtensionActivator()
        if (!exists(helperIn(app)) || !exists(extensionIn(app))) return NoSystemExtensionActivator(noExtension(appName))
        return MacSystemExtensionActivator(helperIn(app), appName)
    }

    internal fun noExtension(appName: String) = "This build of $appName has no camera extension inside."
}

/** One answer of `mobideck-sysext` (`{"state":…,"code":…,"detail":…}`). */
data class HelperReply(val state: String, val code: String? = null, val detail: String? = null)

/** Pure: the helper's output → [HelperReply] → the card's [SystemExtensionStatus] (user-facing texts here). */
object SystemExtensionReplies {
    private val json = Json { ignoreUnknownKeys = true }

    /** The last stdout line that is a JSON object with a "state"; null when there is none (no answer, a crash). */
    fun parse(stdout: String?): HelperReply? = stdout?.lineSequence()?.map(String::trim)?.filter { it.startsWith("{") }
        ?.mapNotNull { line -> runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull() }
        ?.mapNotNull { obj ->
            val state = obj.text("state") ?: return@mapNotNull null
            HelperReply(state, obj.text("code"), obj.text("detail"))
        }
        ?.lastOrNull()

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun status(reply: HelperReply?, appName: String): SystemExtensionStatus {
        // No answer: a hang, a crash, or macOS refusing to launch the helper (e.g. a signature its
        // provisioning profile does not cover; follow-up D34). "Try again" alone could loop.
        if (reply == null) return SystemExtensionStatus.Failed(NO_ANSWER)
        return when (reply.state) {
            "active" -> SystemExtensionStatus.Active
            "needs-approval" -> SystemExtensionStatus.NeedsApproval
            "not-installed" -> SystemExtensionStatus.NotInstalled
            "restart-required" -> SystemExtensionStatus.RestartRequired
            "unsupported" -> SystemExtensionStatus.Unsupported(unsupported(reply.code, appName))
            else -> failed(reply, appName)
        }
    }

    private fun unsupported(code: String?, appName: String): String = when (code) {
        "adhoc-signature" -> "This build of $appName is not signed with a Developer ID, so macOS won't install its camera extension. " +
            "The OBS route below works without it."
        "missing-entitlement" -> "This build of $appName is not allowed to install system extensions (its signature lacks the entitlement). " +
            "The OBS route below works without it."
        "no-extension" -> CameraSystemExtension.noExtension(appName)
        "dry-run" -> "Dry run: the camera extension check stopped before asking macOS."
        else -> "The MobiDeck Camera extension comes with the installed app."
    }

    private fun failed(reply: HelperReply, appName: String): SystemExtensionStatus = SystemExtensionStatus.Failed(
        when (reply.code) {
            // ExtensionManager.swift's unsupportedParentBundleLocation message, for this app.
            "not-in-applications" -> "Move “$appName” to the Applications folder, open it from there, and try again."
            "missing-entitlement" -> unsupported(reply.code, appName)
            "signature-invalid", "validation-failed" -> "macOS rejected the camera extension's signature${reply.detail.suffix()}"
            "forbidden-by-policy" -> "A system policy on this Mac blocks the camera extension."
            "authorization-required" -> "macOS needs an administrator to approve the camera extension. Try again."
            "canceled" -> "The camera extension request was canceled."
            "timeout" -> "macOS did not answer in time. Try again."
            "kept-newer" -> "A newer MobiDeck Camera${reply.detail?.let { " ($it)" }.orEmpty()} is already installed; it was kept."
            else -> reply.detail?.takeIf { it.isNotBlank() } ?: "The camera extension request failed."
        },
    )

    private fun String?.suffix() = if (isNullOrBlank()) "." else ": $this"

    const val NO_ANSWER = "The camera extension helper did not answer. Try again; if it keeps failing, the OBS route below works without it."
}

/**
 * [SystemExtensionActivator] over the bundled helper. Each call runs one short process on [io], one
 * at a time; a second [activate] while one is in flight is ignored. A "kept-newer" answer (another
 * MobiDeck app installed a newer copy of the same extension) is followed by a fresh [refresh], since
 * that copy may well be active.
 */
class MacSystemExtensionActivator(
    private val helper: Path,
    private val appName: String,
    private val statusCommand: ShortCommand = SystemShortCommand(STATUS_TIMEOUT_MS),
    private val activateCommand: ShortCommand = SystemShortCommand(ACTIVATE_TIMEOUT_MS),
    private val openCommand: ShortCommand = SystemShortCommand(),
    private val io: CoroutineContext = Dispatchers.IO,
) : SystemExtensionActivator {
    private val mutableStatus = MutableStateFlow<SystemExtensionStatus>(SystemExtensionStatus.Unknown)
    override val status: StateFlow<SystemExtensionStatus> = mutableStatus.asStateFlow()
    private val lock = Mutex()

    override suspend fun refresh() = lock.withLock { check() }

    override suspend fun activate() {
        if (mutableStatus.value == SystemExtensionStatus.Activating) return
        lock.withLock {
            mutableStatus.value = SystemExtensionStatus.Activating
            val reply = ask(activateCommand, "activate")
            if (reply?.code == "kept-newer") check() else mutableStatus.value = SystemExtensionReplies.status(reply, appName)
        }
    }

    override suspend fun openApprovalSettings() {
        withContext(io) { openCommand.run(listOf(OPEN, CameraSystemExtension.APPROVAL_SETTINGS_URL)) }
    }

    private suspend fun check() {
        mutableStatus.value = SystemExtensionReplies.status(ask(statusCommand, "status"), appName)
    }

    private suspend fun ask(command: ShortCommand, verb: String): HelperReply? =
        SystemExtensionReplies.parse(withContext(io) { command.run(listOf(helper.toString(), verb)) })

    companion object {
        /** The helper's own limits are 15 s / 120 s; these leave it room to answer first. */
        const val STATUS_TIMEOUT_MS = 20_000L
        const val ACTIVATE_TIMEOUT_MS = 130_000L
        private const val OPEN = "/usr/bin/open"
    }
}
