package dev.youdroid.mobideck.desktop.server.settings

import kotlinx.coroutines.flow.StateFlow

// The Settings screen's port. Reference: the settings / accessibility / login-item IPC of
// desktop-companion/app/main.ts and src/settings.ts. The SETTINGS agent implements the native
// edges ([AccessibilityPermission] via AXIsProcessTrusted, [LoginItem]) and applies remote-input
// changes to the running server.

/** This computer's switches as the Settings screen shows them (settings.json + the login item). */
data class DesktopSettings(
    /** settings.json `remoteInput.enabled`: phones may move the pointer and type. Off by default. */
    val remoteInputEnabled: Boolean = false,
    /** settings.json `remoteInput.pointerSpeed`, [minPointerSpeed]..[maxPointerSpeed]. */
    val pointerSpeed: Double = 1.0,
    val startAtLogin: Boolean = false,
    /** settings.json could not be used (defaults shown); user-facing, null when fine. */
    val problem: String? = null,
    /** Phase 6 LOGIN-SWITCH: the login item's finer state for the Settings row ([startAtLogin] is true for Enabled and RequiresApproval). */
    val loginItem: LoginItemStatus = if (startAtLogin) LoginItemStatus.Enabled else LoginItemStatus.Disabled,
) {
    companion object {
        const val MIN_POINTER_SPEED = 0.25
        const val MAX_POINTER_SPEED = 4.0
    }
}

enum class AccessibilityGrant {
    /** Not macOS: nothing to grant. */
    NotRequired,

    /** Not checked yet, or the check is unavailable. */
    Unknown,
    Granted,
    NotGranted,
}

/**
 * macOS Accessibility (needed for hotkeys, typing, remote input). [appName] is the app System
 * Settings lists (the responsible app: "MobiDeck Beta", or Terminal / the IDE in development).
 */
data class AccessibilityState(val grant: AccessibilityGrant, val appName: String)

sealed interface SettingsResult {
    data object Saved : SettingsResult

    /** User-facing; nothing changed. */
    data class Failed(val message: String) : SettingsResult
}

interface SettingsApi {
    val settings: StateFlow<DesktopSettings>
    val accessibility: StateFlow<AccessibilityState>

    /** Reads settings.json and the login item (off the caller's thread). */
    suspend fun load()

    suspend fun setRemoteInput(enabled: Boolean): SettingsResult

    /** Clamped to [DesktopSettings.MIN_POINTER_SPEED]..[DesktopSettings.MAX_POINTER_SPEED]. */
    suspend fun setPointerSpeed(speed: Double): SettingsResult

    suspend fun setStartAtLogin(enabled: Boolean): SettingsResult

    /** Re-checks the Accessibility grant (the user may have just switched it on). */
    suspend fun refreshAccessibility()

    /** Opens System Settings › Privacy & Security › Accessibility (and prompts once, like the reference). */
    suspend fun requestAccessibility()

    /** Phase 6 LOGIN-SWITCH: re-reads the login item's state (the user may have allowed it in System Settings). */
    suspend fun refreshLoginItem() = Unit

    /** Phase 6 LOGIN-SWITCH: opens System Settings › General › Login Items (for [LoginItemStatus.RequiresApproval]). */
    suspend fun openLoginItemSettings() = Unit
}

/** OS edge: the Accessibility trust check. */
interface AccessibilityPermission {
    /** True / false on macOS, null where it cannot be told. */
    fun isTrusted(): Boolean?

    /** Opens the Accessibility pane of System Settings. */
    fun openSettings()
}

/**
 * OS edge: start at login (macOS login item / Windows `HKCU\…\Run`). Phase 6: on macOS the
 * packaged app registers its bundled agent with `SMAppService.agent` (macOS 13+, through a small helper
 * in the bundle; [SmAppServiceLoginItem]) and falls back to a per-user LaunchAgent ([LaunchAgentLoginItem]). Blocking: callers run
 * it on the IO dispatcher. [setEnabled] throws [UnsupportedOperationException] (user-facing message)
 * where it cannot work and [java.io.IOException] when the change failed.
 */
interface LoginItem {
    fun isEnabled(): Boolean

    fun setEnabled(enabled: Boolean)

    /** Phase 6: the finer state for the Settings row (SMAppService can need the user's approval). */
    fun status(): LoginItemStatus = if (isEnabled()) LoginItemStatus.Enabled else LoginItemStatus.Disabled

    /** Phase 6 LOGIN-SWITCH: opens System Settings › General › Login Items, where a [LoginItemStatus.RequiresApproval] item is allowed. */
    fun openApprovalSettings() = Unit

    /**
     * Phase 6 switch-over: takes over a login item an earlier app left under this app's identity (the
     * Electron app's `SMAppService.mainApp` item for the stable bundle ID), so the app starts at login
     * once, tray only. Idempotent; a no-op when there is none. Called once at start, on the IO dispatcher.
     */
    fun adoptLegacy() = Unit
}

/** What the Settings "Start at login" row shows (phase 6). */
sealed interface LoginItemStatus {
    data object Enabled : LoginItemStatus

    data object Disabled : LoginItemStatus

    /** Registered, but the user must allow it in System Settings › General › Login Items (SMAppService `.requiresApproval`). */
    data object RequiresApproval : LoginItemStatus

    /** Cannot be offered here (a development run, not macOS / Windows); [reason] is user-facing. */
    data class Unavailable(val reason: String) : LoginItemStatus
}

/** Stand-in until phase 6 packaging: never enabled, refuses to change. */
object UnsupportedLoginItem : LoginItem {
    override fun isEnabled(): Boolean = false

    override fun setEnabled(enabled: Boolean) = throw UnsupportedOperationException(MESSAGE)

    override fun status(): LoginItemStatus = LoginItemStatus.Unavailable(MESSAGE)

    private const val MESSAGE = "Start at login comes with the installer."
}

/** Stand-in until the native check lands: unknown. */
object UnknownAccessibility : AccessibilityPermission {
    override fun isTrusted(): Boolean? = null

    override fun openSettings() = Unit
}
