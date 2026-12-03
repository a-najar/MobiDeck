package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityPermission
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import dev.youdroid.mobideck.desktop.server.settings.AgentServiceStatus
import dev.youdroid.mobideck.desktop.server.settings.InstanceLock
import dev.youdroid.mobideck.desktop.server.settings.LoginHelper
import dev.youdroid.mobideck.desktop.server.settings.LoginHelperResult
import dev.youdroid.mobideck.desktop.server.settings.LoginItem
import dev.youdroid.mobideck.desktop.server.settings.LoginItemStatus
import dev.youdroid.mobideck.desktop.server.settings.SmAppServiceLoginItem
import dev.youdroid.mobideck.desktop.server.settings.SettingsApi
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import kotlinx.coroutines.flow.MutableStateFlow

/** Scriptable [SettingsApi]: tests set the flows and read the recorded commands. */
open class FakeSettingsApi(
    initial: DesktopSettings = DesktopSettings(),
    accessibility: AccessibilityState = AccessibilityState(AccessibilityGrant.NotGranted, "MobiDeck Beta"),
) : SettingsApi {
    override val settings = MutableStateFlow(initial)
    override val accessibility = MutableStateFlow(accessibility)

    var loads = 0
        private set
    var accessibilityRequests = 0
        private set

    /** When set, every setter answers this instead of saving. */
    var failure: String? = null

    override suspend fun load() {
        loads++
    }

    override suspend fun setRemoteInput(enabled: Boolean): SettingsResult = save { it.copy(remoteInputEnabled = enabled) }

    override suspend fun setPointerSpeed(speed: Double): SettingsResult =
        save { it.copy(pointerSpeed = speed.coerceIn(DesktopSettings.MIN_POINTER_SPEED, DesktopSettings.MAX_POINTER_SPEED)) }

    override suspend fun setStartAtLogin(enabled: Boolean): SettingsResult =
        save { it.copy(startAtLogin = enabled, loginItem = loginItemOnSave?.takeIf { enabled } ?: if (enabled) LoginItemStatus.Enabled else LoginItemStatus.Disabled) }

    // ---- LOGIN-SWITCH (phase 6) ----
    /** When set, the state an enabling save leads to (e.g. RequiresApproval, as SMAppService can answer). */
    var loginItemOnSave: LoginItemStatus? = null

    /** When set, the state the next [refreshLoginItem] / [openLoginItemSettings] finds (the user allowed it meanwhile). */
    var loginItemOnRefresh: LoginItemStatus? = null

    var loginItemRefreshes = 0
        private set
    var loginItemSettingsOpened = 0
        private set

    override suspend fun refreshLoginItem() {
        loginItemRefreshes++
        val next = loginItemOnRefresh ?: return
        settings.value = settings.value.copy(loginItem = next, startAtLogin = next == LoginItemStatus.Enabled || next == LoginItemStatus.RequiresApproval)
    }

    override suspend fun openLoginItemSettings() {
        loginItemSettingsOpened++
        refreshLoginItem()
    }
    // ---- LOGIN-SWITCH end ----

    var accessibilityRefreshes = 0
        private set

    /** When set, the grant the [refreshesUntilGrant]-th re-check finds (the user switched it on meanwhile). */
    var grantOnRefresh: AccessibilityGrant? = null
    var refreshesUntilGrant = 1

    override suspend fun refreshAccessibility() {
        accessibilityRefreshes++
        val grant = grantOnRefresh ?: return
        if (accessibilityRefreshes >= refreshesUntilGrant) accessibility.value = accessibility.value.copy(grant = grant)
    }

    override suspend fun requestAccessibility() {
        accessibilityRequests++
    }

    private fun save(change: (DesktopSettings) -> DesktopSettings): SettingsResult {
        failure?.let { return SettingsResult.Failed(it) }
        settings.value = change(settings.value)
        return SettingsResult.Saved
    }
}

class FakeAccessibilityPermission(var trusted: Boolean? = false) : AccessibilityPermission {
    var opened = 0
        private set

    override fun isTrusted(): Boolean? = trusted

    override fun openSettings() {
        opened++
    }
}

/**
 * Scriptable [LoginItem]. Phase 6: [approvalNeeded] models SMAppService's `.requiresApproval` (an
 * enabled item reports [LoginItemStatus.RequiresApproval]); [unavailable] / [failure] make
 * [setEnabled] throw as the real items do; [changes] records every requested change.
 */
class FakeLoginItem(
    var on: Boolean = false,
    var approvalNeeded: Boolean = false,
    /** When set, [setEnabled] throws [UnsupportedOperationException] with it and [status] is Unavailable. */
    var unavailable: String? = null,
    /** When set, [setEnabled] throws [java.io.IOException] with it (nothing changes). */
    var failure: String? = null,
) : LoginItem {
    val changes = mutableListOf<Boolean>()

    override fun isEnabled(): Boolean = on

    override fun setEnabled(enabled: Boolean) {
        unavailable?.let { throw UnsupportedOperationException(it) }
        changes += enabled
        failure?.let { throw java.io.IOException(it) }
        on = enabled
    }

    override fun status(): LoginItemStatus = when {
        unavailable != null -> LoginItemStatus.Unavailable(unavailable!!)
        on && approvalNeeded -> LoginItemStatus.RequiresApproval
        on -> LoginItemStatus.Enabled
        else -> LoginItemStatus.Disabled
    }

    // ---- LOGIN-SWITCH (phase 6) ----
    /** How often System Settings › Login Items was "opened" (never for real). */
    var approvalSettingsOpened = 0
        private set

    /** When set, the user allows the item while System Settings is open: [approvalNeeded] clears. */
    var approveWhenOpened = false

    override fun openApprovalSettings() {
        approvalSettingsOpened++
        if (approveWhenOpened) approvalNeeded = false
    }

    /** How often [adoptLegacy] ran. */
    var legacyAdoptions = 0
        private set

    override fun adoptLegacy() {
        legacyAdoptions++
    }
}

/**
 * Dry-run [LoginHelper] (phase 6 LOGIN-SWITCH): a scripted `SMAppService.agent` that never touches
 * ServiceManagement. [state] is the agent's status word; [refuseRegister] makes `register` fail as an
 * ad-hoc signed build's does; [runs] records every call.
 */
class FakeLoginHelper(
    var state: AgentServiceStatus = AgentServiceStatus.NotRegistered,
    var refuseRegister: String? = null,
    /** When true, a registration needs the user's approval (state becomes RequiresApproval). */
    var approvalNeeded: Boolean = false,
    /** When set, every run answers this instead (a broken helper). */
    var broken: LoginHelperResult? = null,
    /** `SMAppService.mainApp`'s status word: the Electron app's "open at login" under the same bundle ID. */
    var legacy: AgentServiceStatus = AgentServiceStatus.NotRegistered,
) : LoginHelper {
    val runs = mutableListOf<List<String>>()

    override fun run(args: List<String>): LoginHelperResult {
        runs += args
        broken?.let { return it }
        return when (args.firstOrNull()) {
            SmAppServiceLoginItem.STATUS -> LoginHelperResult(0, state.word)
            SmAppServiceLoginItem.REGISTER -> refuseRegister?.let { LoginHelperResult(1, error = it) } ?: run {
                state = if (approvalNeeded) AgentServiceStatus.RequiresApproval else AgentServiceStatus.Enabled
                LoginHelperResult(0)
            }
            SmAppServiceLoginItem.UNREGISTER -> LoginHelperResult(0).also { state = AgentServiceStatus.NotRegistered }
            SmAppServiceLoginItem.OPEN_SETTINGS -> LoginHelperResult(0)
            SmAppServiceLoginItem.LEGACY_STATUS -> LoginHelperResult(0, legacy.word)
            SmAppServiceLoginItem.LEGACY_UNREGISTER -> LoginHelperResult(0).also { legacy = AgentServiceStatus.NotRegistered }
            else -> LoginHelperResult(64, error = "usage")
        }
    }
}

/** In-memory [InstanceLock]: [heldElsewhere] = another copy of the app is running. */
class FakeInstanceLock(var heldElsewhere: Boolean = false) : InstanceLock {
    var held = false
        private set

    override fun tryAcquire(): Boolean = (!heldElsewhere).also { held = it }

    override fun release() {
        held = false
    }
}
// ---- LOGIN-SWITCH end ----
