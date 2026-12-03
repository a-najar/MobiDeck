package dev.youdroid.mobideck.desktop.app.status

import dev.youdroid.mobideck.desktop.app.companion.ServerCommand
import dev.youdroid.mobideck.desktop.app.companion.StatusPill
import dev.youdroid.mobideck.desktop.app.companion.TrayMenuState
import dev.youdroid.mobideck.desktop.app.companion.accessibilityWarning
import dev.youdroid.mobideck.desktop.app.companion.discoveryWarning
import dev.youdroid.mobideck.desktop.app.companion.formatPairingCode
import dev.youdroid.mobideck.desktop.app.companion.pairingPauseNotice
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the banner calls the app until the responsible app is known (renderer.ts default). */
private const val DEFAULT_APP_NAME = "MobiDeck"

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
    /** Pairing is paused after repeated wrong codes (D1): how long, and that New code lifts it. */
    val pairingPause: String?,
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
    /** The Accessibility grant and the responsible app's name (`SettingsApi.accessibility`; D3). */
    private val accessibility: StateFlow<AccessibilityState>? = null,
    /** This computer's LAN IPv4 addresses, for the QR / address list while mDNS does not advertise (off the UI thread). */
    private val lanAddresses: suspend () -> List<String> = { emptyList() },
    /** Wall-clock millis, the clock [CompanionApi.pairingPausedUntil] is in (virtual time in tests). */
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val busy = MutableStateFlow(false)
    private val fallbackHosts = MutableStateFlow<List<String>>(emptyList())

    private data class ServerSnapshot(
        val status: ServerStatus,
        val code: String?,
        val devices: List<PairedDevice>,
        val discovery: DiscoveryStatus,
    )

    private data class Notices(val configWarning: String?, val accessibilityBlocked: Boolean, val accessibility: AccessibilityState?)

    private val server = combine(api.status, api.pairingCode, api.pairedDevices, api.discovery, ::ServerSnapshot)
    private val notices = combine(api.configWarning, api.accessibilityBlocked, accessibility ?: flowOf(null), ::Notices)

    /** Milliseconds left of a pairing pause, ticking once a second; null when not paused. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val pauseLeft: Flow<Long?> = api.pairingPausedUntil.flatMapLatest { until ->
        if (until == null) {
            flowOf(null)
        } else {
            flow {
                while (true) {
                    val left = until - now()
                    if (left <= 0) break
                    emit(left)
                    delay(left % 1_000 + if (left % 1_000 == 0L) 1_000 else 0) // the next whole second
                }
                emit(null)
            }
        }
    }

    val state: StateFlow<StatusUiState> =
        combine(server, notices, fallbackHosts, busy, pauseLeft) { snapshot, notes, fallback, isBusy, pause ->
            uiState(snapshot, notes, fallback, isBusy, pause)
        }
            .stateIn(
                scope,
                SharingStarted.Eagerly,
                uiState(
                    ServerSnapshot(api.status.value, api.pairingCode.value, api.pairedDevices.value, api.discovery.value),
                    Notices(api.configWarning.value, api.accessibilityBlocked.value, accessibility?.value),
                    emptyList(),
                    false,
                    api.pairingPausedUntil.value?.let { it - now() },
                ),
            )

    init {
        // Not advertising (mDNS failed or still starting): pair by this computer's own addresses, as
        // the reference does (its QR never depends on mDNS).
        scope.launch {
            combine(api.status, api.discovery) { status, discovery -> status is ServerStatus.Running && discovery !is DiscoveryStatus.Advertising }
                .distinctUntilChanged()
                .collectLatest { needed -> fallbackHosts.value = if (needed) lanAddresses() else emptyList() }
        }
    }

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

    private fun uiState(snapshot: ServerSnapshot, notices: Notices, fallback: List<String>, isBusy: Boolean, pauseLeft: Long?): StatusUiState {
        val (status, code, devices, discovery) = snapshot
        val running = status as? ServerStatus.Running
        val link = pairingLink(status, code, discovery, fallback)
        val access = notices.accessibility
        return StatusUiState(
            status = status,
            pill = statusPill(status, devices),
            serverName = running?.serverName,
            problem = problemMessage(status),
            pairingCode = running?.let { formatPairingCode(code) },
            addresses = reachableAddresses(status, discovery).ifEmpty { running?.let { r -> fallback.map { "$it:${r.port}" } }.orEmpty() },
            pairingLink = link,
            pairingQr = link?.let(qr::encode),
            discoveryWarning = discoveryWarning(status, discovery),
            configWarning = notices.configWarning,
            // D3: names the app System Settings lists; gone once the grant is on (re-checked by Settings).
            accessibilityWarning = accessibilityWarning(
                blocked = notices.accessibilityBlocked && access?.grant != AccessibilityGrant.Granted,
                app = access?.appName ?: DEFAULT_APP_NAME,
            ),
            pairingPause = running?.let { pairingPauseNotice(pauseLeft) },
            tray = trayMenu(status, code, devices),
            busy = isBusy,
        )
    }
}
