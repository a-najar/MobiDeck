package dev.youdroid.mobideck.desktop.app.companion

import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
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

/** One paired phone as the window shows it. The "last seen" text is derived at draw time ([deviceSubtitle]). */
data class DeviceRowState(
    val deviceId: String,
    val name: String,
    val connected: Boolean,
    val lastSeenAt: String,
    /** First click on Remove arms the row; a second click within [CompanionViewModel.REVOKE_CONFIRM_MS] revokes. */
    val armed: Boolean,
)

data class CompanionUiState(
    val status: ServerStatus,
    val pill: StatusPill,
    /** "“Studio Mac”" while running; null otherwise (the header then shows the pill only). */
    val serverName: String?,
    /** Why the server is not running (port in use, config error…), with a Retry button. */
    val problem: String?,
    /** The grouped code ("123 456") while running, else null (the pairing panel is hidden). */
    val pairingCode: String?,
    val addresses: List<String>,
    val discoveryWarning: String?,
    val devices: List<DeviceRowState>,
    val tray: TrayMenuState,
    /** A start/stop is in flight; the toggle buttons are disabled meanwhile. */
    val busy: Boolean,
)

/**
 * State holder of the companion window and the tray, over [CompanionApi] only (no server
 * internals). State is a single [StateFlow]; intents are plain functions. [scope] is the app's UI
 * scope (`Dispatchers.Main`), a test scope in tests.
 */
class CompanionViewModel(
    private val api: CompanionApi,
    private val scope: CoroutineScope,
) {
    private val armed = MutableStateFlow<Set<String>>(emptySet())
    private val busy = MutableStateFlow(false)
    private val disarmJobs = mutableMapOf<String, Job>()

    private data class ServerSnapshot(
        val status: ServerStatus,
        val code: String?,
        val devices: List<PairedDevice>,
        val discovery: DiscoveryStatus,
    )

    private val server = combine(api.status, api.pairingCode, api.pairedDevices, api.discovery, ::ServerSnapshot)

    val state: StateFlow<CompanionUiState> =
        combine(server, armed, busy) { snapshot, armedIds, isBusy -> uiState(snapshot, armedIds, isBusy) }
            .stateIn(
                scope,
                SharingStarted.Eagerly,
                uiState(
                    ServerSnapshot(api.status.value, api.pairingCode.value, api.pairedDevices.value, api.discovery.value),
                    emptySet(),
                    false,
                ),
            )

    fun start() = runServerCommand { api.start() }

    fun stop() = runServerCommand { api.stop() }

    /** Same as [start]; named for the Retry button of the problem banner. */
    fun retry() = start()

    fun toggleServer() = when (state.value.tray.serverToggle) {
        ServerCommand.Start -> start()
        ServerCommand.Stop -> stop()
    }

    fun rotatePairingCode() = api.rotatePairingCode()

    /** Two-step remove, as in the Electron window: arm, then confirm within [REVOKE_CONFIRM_MS]. */
    fun requestRevoke(deviceId: String) {
        if (deviceId in armed.value) {
            disarm(deviceId)
            api.revoke(deviceId)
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

    private fun runServerCommand(command: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                command()
            } finally {
                busy.value = false
            }
        }
    }

    private fun uiState(snapshot: ServerSnapshot, armedIds: Set<String>, isBusy: Boolean): CompanionUiState {
        val (status, code, devices, discovery) = snapshot
        val running = status as? ServerStatus.Running
        return CompanionUiState(
            status = status,
            pill = statusPill(status, devices),
            serverName = running?.serverName,
            problem = problemMessage(status),
            pairingCode = running?.let { formatPairingCode(code) },
            addresses = reachableAddresses(status, discovery),
            discoveryWarning = discoveryWarning(status, discovery),
            devices = orderDevices(devices).map { device ->
                DeviceRowState(
                    deviceId = device.deviceId,
                    name = displayName(device.deviceName),
                    connected = device.connected,
                    lastSeenAt = device.lastSeenAt,
                    armed = device.deviceId in armedIds,
                )
            },
            tray = trayMenu(status, code, devices),
            busy = isBusy,
        )
    }

    companion object {
        const val REVOKE_CONFIRM_MS = 3_000L
    }
}
