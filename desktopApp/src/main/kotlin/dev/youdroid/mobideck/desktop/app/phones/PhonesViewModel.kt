package dev.youdroid.mobideck.desktop.app.phones

import dev.youdroid.mobideck.desktop.app.companion.displayName
import dev.youdroid.mobideck.desktop.app.companion.orderDevices
import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.api.KeyFailureNotice
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One paired phone as the window shows it. The "last seen" text is derived at draw time (`deviceSubtitle`). */
data class DeviceRowState(
    val deviceId: String,
    val name: String,
    val connected: Boolean,
    val lastSeenAt: String,
    /** First click on Remove arms the row; a second click within [PhonesViewModel.REVOKE_CONFIRM_MS] revokes. */
    val armed: Boolean,
)

/** One entry of "Recent key failures"; the time text is derived at draw time from [atMillis]. */
data class FailureRowState(val keyId: String, val message: String, val atMillis: Long)

data class PhonesUiState(
    val devices: List<DeviceRowState>,
    /** Newest first. */
    val failures: List<FailureRowState>,
)

/** State holder of the Phones screen: paired phones (two-step remove) and recent key failures. */
class PhonesViewModel(
    private val api: CompanionApi,
    private val scope: CoroutineScope,
) {
    private val armed = MutableStateFlow<Set<String>>(emptySet())
    private val disarmJobs = mutableMapOf<String, Job>()

    val state: StateFlow<PhonesUiState> =
        combine(api.pairedDevices, api.recentFailures, armed, ::uiState)
            .stateIn(scope, SharingStarted.Eagerly, uiState(api.pairedDevices.value, api.recentFailures.value, emptySet()))

    /** Two-step remove, as in the Electron window: arm, then confirm within [REVOKE_CONFIRM_MS]. */
    fun requestRevoke(deviceId: String) {
        if (deviceId in armed.value) {
            disarm(deviceId)
            scope.launch { api.revoke(deviceId) }
            return
        }
        armed.update { it + deviceId }
        disarmJobs[deviceId] = scope.launch {
            delay(REVOKE_CONFIRM_MS)
            disarm(deviceId)
        }
    }

    private fun disarm(deviceId: String) {
        disarmJobs.remove(deviceId)?.cancel()
        armed.update { it - deviceId }
    }

    private fun uiState(devices: List<PairedDevice>, failures: List<KeyFailureNotice>, armedIds: Set<String>) = PhonesUiState(
        devices = orderDevices(devices).map { device ->
            DeviceRowState(
                deviceId = device.deviceId,
                name = displayName(device.deviceName),
                connected = device.connected,
                lastSeenAt = device.lastSeenAt,
                armed = device.deviceId in armedIds,
            )
        },
        failures = failures.map { FailureRowState(it.keyId, it.message, it.atMillis) },
    )

    companion object {
        const val REVOKE_CONFIRM_MS = 3_000L
    }
}
