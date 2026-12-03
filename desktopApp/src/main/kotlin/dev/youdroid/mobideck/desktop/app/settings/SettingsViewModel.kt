package dev.youdroid.mobideck.desktop.app.settings

import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import dev.youdroid.mobideck.desktop.server.settings.LoginItemStatus
import dev.youdroid.mobideck.desktop.server.settings.SettingsApi
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: DesktopSettings,
    val accessibility: AccessibilityState,
    /** The last change could not be saved; user-facing. */
    val error: String? = null,
    /** A pointer speed being saved: shown until the save answers, so the slider doesn't jump back. */
    val pendingPointerSpeed: Double? = null,
    /** After "Grant access…": the grant is re-checked every few seconds until it is on. */
    val waitingForGrant: Boolean = false,
    /** Phase 6: after "Allow in System Settings": the login item is re-checked until it is allowed. */
    val waitingForLoginApproval: Boolean = false,
) {
    /** Phase 6: the "Start at login" row's state (SMAppService / LaunchAgent). */
    val loginItem: LoginItemStatus get() = settings.loginItem

    /** The toggle works (it is disabled, with [startAtLoginHelp] saying why, when the item is unavailable). */
    val startAtLoginAvailable: Boolean get() = loginItem !is LoginItemStatus.Unavailable

    /** Show "Allow in System Settings": macOS registered the item but waits for the user's OK. */
    val loginNeedsApproval: Boolean get() = loginItem == LoginItemStatus.RequiresApproval

    /** The line under the "Start at login" row, or null. */
    val startAtLoginHelp: String?
        get() = when (val item = loginItem) {
            LoginItemStatus.RequiresApproval -> loginApprovalHelp(accessibility.appName)
            is LoginItemStatus.Unavailable -> item.reason
            LoginItemStatus.Enabled, LoginItemStatus.Disabled -> null
        }

    /** Show the Accessibility card (macOS only). */
    val showAccessibility: Boolean get() = accessibility.grant != AccessibilityGrant.NotRequired

    val pointerSpeed: Double get() = pendingPointerSpeed ?: settings.pointerSpeed

    /** The speed applies to remote input only: the slider is disabled while it is off (as the reference). */
    val pointerSpeedEnabled: Boolean get() = settings.remoteInputEnabled

    /** The "what to do" line under the Accessibility card while access is not granted. */
    val accessibilityHelp: String?
        get() = if (accessibility.grant == AccessibilityGrant.NotGranted) accessibilityHelp(accessibility.appName) else null
}

/**
 * The Settings screen's state holder over [SettingsApi]: remote input and its pointer speed,
 * Accessibility (with a re-check loop after "Grant access…", as the reference re-checks on window
 * focus) and start at login. State is one [StateFlow]; intents are plain functions.
 *
 * [accessibilityBlocks] emits each time macOS refused our input or keystrokes (the companion's
 * `accessibilityBlocks`); the grant is re-checked then, as the reference's window does on
 * `accessibilityBlocked`, so the Settings card and the Status banner follow a revoked grant.
 */
class SettingsViewModel(
    private val settings: SettingsApi,
    private val scope: CoroutineScope,
    private val grantPollMs: Long = GRANT_POLL_MS,
    private val grantPolls: Int = GRANT_POLLS,
    accessibilityBlocks: Flow<Unit> = emptyFlow(),
) {
    private val error = MutableStateFlow<String?>(null)
    private val pendingSpeed = MutableStateFlow<Double?>(null)
    private val waitingForGrant = MutableStateFlow(false)
    private val waitingForLoginApproval = MutableStateFlow(false)
    private var grantWatch: Job? = null
    private var loginWatch: Job? = null

    val state: StateFlow<SettingsUiState> =
        combine(settings.settings, settings.accessibility, error, pendingSpeed, combine(waitingForGrant, waitingForLoginApproval, ::Pair)) { s, a, e, p, (grant, login) ->
            SettingsUiState(s, a, e, p, grant, login)
        }.stateIn(scope, SharingStarted.Eagerly, SettingsUiState(settings.settings.value, settings.accessibility.value))

    init {
        scope.launch { accessibilityBlocks.collect { settings.refreshAccessibility() } }
    }

    fun load() = run { settings.load() }

    fun setRemoteInput(enabled: Boolean) = save { settings.setRemoteInput(enabled) }

    /** Saves the speed the slider was released at; it is shown at once, the stored one again if the save fails. */
    fun setPointerSpeed(speed: Double) {
        pendingSpeed.value = speed
        save {
            settings.setPointerSpeed(speed).also { pendingSpeed.value = null }
        }
    }

    fun setStartAtLogin(enabled: Boolean) = save { settings.setStartAtLogin(enabled) }

    /** Opens System Settings (prompting once), then re-checks until access is granted or [grantPolls] checks passed. */
    fun requestAccessibility() {
        grantWatch?.cancel()
        grantWatch = scope.launch {
            waitingForGrant.value = true
            try {
                settings.requestAccessibility()
                repeat(grantPolls) {
                    if (granted()) return@launch
                    delay(grantPollMs)
                    settings.refreshAccessibility()
                }
            } finally {
                waitingForGrant.value = false
            }
        }
    }

    /** Re-checks the grant (the Settings screen calls it each time it is shown). */
    fun refreshAccessibility() = run { settings.refreshAccessibility() }

    /** Phase 6: re-reads the login item (the Settings screen calls it each time it is shown). */
    fun refreshLoginItem() = run { settings.refreshLoginItem() }

    /**
     * Phase 6: opens System Settings › General › Login Items, then re-checks until the item is no
     * longer waiting for approval or [grantPolls] checks passed (the same cadence as the grant).
     */
    fun openLoginItemSettings() {
        loginWatch?.cancel()
        loginWatch = scope.launch {
            waitingForLoginApproval.value = true
            try {
                settings.openLoginItemSettings()
                repeat(grantPolls) {
                    if (settings.settings.value.loginItem != LoginItemStatus.RequiresApproval) return@launch
                    delay(grantPollMs)
                    settings.refreshLoginItem()
                }
            } finally {
                waitingForLoginApproval.value = false
            }
        }
    }

    private fun granted() = settings.accessibility.value.grant.let { it == AccessibilityGrant.Granted || it == AccessibilityGrant.NotRequired }

    private fun run(command: suspend () -> Unit) {
        scope.launch { command() }
    }

    private fun save(command: suspend () -> SettingsResult) {
        scope.launch {
            error.value = (command() as? SettingsResult.Failed)?.message
        }
    }

    companion object {
        const val GRANT_POLL_MS = 2_000L

        /** Two minutes of re-checks: long enough to find the switch in System Settings. */
        const val GRANT_POLLS = 60
    }
}
