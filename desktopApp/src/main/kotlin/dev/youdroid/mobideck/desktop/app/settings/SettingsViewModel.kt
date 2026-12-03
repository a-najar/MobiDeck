package dev.youdroid.mobideck.desktop.app.settings

import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import dev.youdroid.mobideck.desktop.server.settings.SettingsApi
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: DesktopSettings,
    val accessibility: AccessibilityState,
    /** The last change could not be saved; user-facing. */
    val error: String? = null,
) {
    /** Show the Accessibility card (macOS only). */
    val showAccessibility: Boolean get() = accessibility.grant != AccessibilityGrant.NotRequired
}

/**
 * The Settings screen's state holder (FOUNDATION skeleton over [SettingsApi]). The SETTINGS agent owns
 * this file and grows it (pointer-speed slider debounce, Accessibility panel, start at login).
 */
class SettingsViewModel(
    private val settings: SettingsApi,
    private val scope: CoroutineScope,
) {
    private val error = MutableStateFlow<String?>(null)

    val state: StateFlow<SettingsUiState> =
        combine(settings.settings, settings.accessibility, error, ::SettingsUiState)
            .stateIn(scope, SharingStarted.Eagerly, SettingsUiState(settings.settings.value, settings.accessibility.value))

    fun load() = run { settings.load() }

    fun setRemoteInput(enabled: Boolean) = save { settings.setRemoteInput(enabled) }

    fun setPointerSpeed(speed: Double) = save { settings.setPointerSpeed(speed) }

    fun setStartAtLogin(enabled: Boolean) = save { settings.setStartAtLogin(enabled) }

    fun requestAccessibility() = run { settings.requestAccessibility() }

    fun refreshAccessibility() = run { settings.refreshAccessibility() }

    private fun run(command: suspend () -> Unit) {
        scope.launch { command() }
    }

    private fun save(command: suspend () -> SettingsResult) {
        scope.launch {
            error.value = (command() as? SettingsResult.Failed)?.message
        }
    }
}
