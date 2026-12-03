package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityPermission
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import dev.youdroid.mobideck.desktop.server.settings.LoginItem
import dev.youdroid.mobideck.desktop.server.settings.LoginItemStatus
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

    override suspend fun setStartAtLogin(enabled: Boolean): SettingsResult = save { it.copy(startAtLogin = enabled) }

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
}
