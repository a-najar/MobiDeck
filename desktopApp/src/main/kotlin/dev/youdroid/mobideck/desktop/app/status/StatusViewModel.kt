package dev.youdroid.mobideck.desktop.app.status

import dev.youdroid.mobideck.desktop.app.companion.ServerCommand
import dev.youdroid.mobideck.desktop.app.companion.StatusPill
import dev.youdroid.mobideck.desktop.app.companion.TrayMenuState
import dev.youdroid.mobideck.desktop.app.companion.accessibilityWarning
import dev.youdroid.mobideck.desktop.app.companion.discoveryWarning
import dev.youdroid.mobideck.desktop.app.companion.formatPairingCode
import dev.youdroid.mobideck.desktop.app.companion.problemMessage
import dev.youdroid.mobideck.desktop.app.companion.reachableAddresses
import dev.youdroid.mobideck.desktop.app.companion.statusPill
import dev.youdroid.mobideck.desktop.app.companion.trayMenu
import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.pairing.NoQrEncoder
import dev.youdroid.mobideck.desktop.server.pairing.QrEncoder
import dev.youdroid.mobideck.desktop.server.pairing.QrMatrix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The Status / Pairing screen and the tray menu. */
data class StatusUiState(
    val status: ServerStatus,
    val pill: StatusPill,
    /** "Studio Mac" while running; null otherwise (the header then shows the pill only). */
    val serverName: String?,
    /** Why the server is not running (port in use, config error…), with a Retry button. */
    val problem: String?,
    /** The grouped code ("123 456") while running, else null (the pairing panel is hidden). */
    val pairingCode: String?,
    val addresses: List<String>,
    /** The `mobideck://pair?…` link while running with a LAN address (the QR code's text). */
    val pairingLink: String?,
    /** The QR symbol of [pairingLink], or null (no link, or no encoder yet). */
    val pairingQr: QrMatrix?,
    val discoveryWarning: String?,
    /** An unusable edit to profile.json / settings.json while the server keeps running. */
    val configWarning: String?,
    val accessibilityWarning: String?,
    val tray: TrayMenuState,
    /** A start/stop is in flight; the toggle buttons are disabled meanwhile. */
    val busy: Boolean,
)

/**
 * State holder of the Status screen and the tray, over [CompanionApi]. State is one [StateFlow];
 * intents are plain functions. [scope] is the app's UI scope (`Dispatchers.Main`), a test scope in tests.
 */
class StatusViewModel(
    private val api: CompanionApi,
    private val scope: CoroutineScope,
    private val qr: QrEncoder = NoQrEncoder,
) {
    private val busy = MutableStateFlow(false)

    private data class ServerSnapshot(
        val status: ServerStatus,
        val code: String?,
        val devices: List<PairedDevice>,
        val discovery: DiscoveryStatus,
    )

    private data class Notices(val configWarning: String?, val accessibilityBlocked: Boolean)

    private val server = combine(api.status, api.pairingCode, api.pairedDevices, api.discovery, ::ServerSnapshot)
    private val notices = combine(api.configWarning, api.accessibilityBlocked, ::Notices)

    val state: StateFlow<StatusUiState> =
        combine(server, notices, busy) { snapshot, notes, isBusy -> uiState(snapshot, notes, isBusy) }
            .stateIn(
                scope,
                SharingStarted.Eagerly,
                uiState(
                    ServerSnapshot(api.status.value, api.pairingCode.value, api.pairedDevices.value, api.discovery.value),
                    Notices(api.configWarning.value, api.accessibilityBlocked.value),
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

    private fun uiState(snapshot: ServerSnapshot, notices: Notices, isBusy: Boolean): StatusUiState {
        val (status, code, devices, discovery) = snapshot
        val running = status as? ServerStatus.Running
        val link = pairingLink(status, code, discovery)
        return StatusUiState(
            status = status,
            pill = statusPill(status, devices),
            serverName = running?.serverName,
            problem = problemMessage(status),
            pairingCode = running?.let { formatPairingCode(code) },
            addresses = reachableAddresses(status, discovery),
            pairingLink = link,
            pairingQr = link?.let(qr::encode),
            discoveryWarning = discoveryWarning(status, discovery),
            configWarning = notices.configWarning,
            accessibilityWarning = accessibilityWarning(notices.accessibilityBlocked),
            tray = trayMenu(status, code, devices),
            busy = isBusy,
        )
    }
}
