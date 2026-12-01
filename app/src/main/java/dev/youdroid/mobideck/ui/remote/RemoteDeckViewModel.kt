package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.HapticStrength
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.youdroid.mobideck.MobiDeckApplication
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.TouchStrip
import dev.youdroid.mobideck.domain.remote.StripPosition
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.domain.remote.parseManualAddress
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class KeyFeedback { Pending, Success, Failure }

data class RemoteDeckUiState(
    val connection: ConnectionState = ConnectionState.Idle,
    val discovered: List<DesktopEndpoint> = emptyList(),
    val isSearching: Boolean = false,
    val manualAddress: String = "",
    val manualAddressInvalid: Boolean = false,
    val pairingCode: String = "",
    val pageIndex: Int = 0,
    val keyFeedback: Map<String, KeyFeedback> = emptyMap(),
    /** Message from the desktop for the last failed press (e.g. "Not available on this computer"). */
    val pressError: String? = null,
    /** Verified PNG bytes by hash, for keys (and strip items) that have a picture. */
    val keyImages: Map<String, ByteArray> = emptyMap(),
    /** The Touch Bar–style strip from the desktop, if it sends one. */
    val strip: TouchStrip? = null,
    /** Where the strip sits; chosen on the phone. */
    val stripPosition: StripPosition = StripPosition.Bottom,
    val hapticStrength: HapticStrength = HapticStrength.Medium,
    val releaseClick: Boolean = true,
)

class RemoteDeckViewModel(
    private val remote: DeckRemote,
    private val discovery: DesktopDiscovery,
    private val store: PairingStore,
    private val preferences: DeckPreferences,
    private val feedbackHoldMs: Long = FEEDBACK_HOLD_MS,
) : ViewModel() {

    private val local = MutableStateFlow(RemoteDeckUiState())
    private var discoveryJob: Job? = null
    private var localNetworkReady = false

    val state: StateFlow<RemoteDeckUiState> = combine(remote.state, remote.keyImages, remote.strip, displayPrefs(), local) { connection, images, strip, prefs, ui ->
        val pageCount = connection.profileOrNull()?.pages?.size ?: 0
        ui.copy(
            connection = connection,
            keyImages = images,
            strip = strip,
            stripPosition = prefs.stripPosition,
            hapticStrength = prefs.hapticStrength,
            releaseClick = prefs.releaseClick,
            pageIndex = ui.pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), local.value.copy(
        stripPosition = preferences.stripPosition.value,
        hapticStrength = preferences.hapticStrength.value,
        releaseClick = preferences.releaseClick.value,
    ))

    init {
        viewModelScope.launch { remote.pressResults.collect(::onPressResult) }
        viewModelScope.launch {
            remote.state.map { it.wantsDiscovery() }.distinctUntilChanged().collect { wanted ->
                if (wanted && localNetworkReady) startDiscovery() else stopDiscovery()
            }
        }
    }

    /** Called once the local-network permission is granted (or not needed on this OS). */
    fun onLocalNetworkReady() {
        if (localNetworkReady) return
        localNetworkReady = true
        if (remote.state.value.wantsDiscovery()) startDiscovery()
        if (remote.state.value is ConnectionState.Idle) {
            store.lastEndpoint()?.takeIf { store.tokenFor(it) != null }?.let(remote::connect)
        }
    }

    fun onRefreshDiscovery() {
        if (localNetworkReady) startDiscovery()
    }

    fun onConnect(endpoint: DesktopEndpoint) = remote.connect(endpoint)

    fun onManualAddressChange(text: String) = local.update { it.copy(manualAddress = text, manualAddressInvalid = false) }

    fun onConnectManual() {
        val endpoint = parseManualAddress(local.value.manualAddress)
        if (endpoint == null) local.update { it.copy(manualAddressInvalid = true) } else remote.connect(endpoint)
    }

    fun onPairingCodeChange(text: String) {
        val digits = text.filter(Char::isDigit).take(PAIRING_CODE_LENGTH)
        local.update { it.copy(pairingCode = digits) }
        if (digits.length == PAIRING_CODE_LENGTH) onSubmitPairing()
    }

    fun onSubmitPairing() {
        val code = local.value.pairingCode
        if (code.length != PAIRING_CODE_LENGTH) return
        local.update { it.copy(pairingCode = "") }
        remote.pair(code)
    }

    /** Leave the current desktop (or cancel pairing) and go back to the picker. */
    fun onDisconnect() {
        local.update { it.copy(pairingCode = "", keyFeedback = emptyMap(), pressError = null, pageIndex = 0) }
        remote.disconnect()
    }

    fun onPageSelected(index: Int) = local.update { it.copy(pageIndex = index) }

    fun onKeyPressed(keyId: String) {
        if (remote.state.value !is ConnectionState.Connected) return
        local.update { it.copy(keyFeedback = it.keyFeedback + (keyId to KeyFeedback.Pending), pressError = null) }
        remote.press(keyId)
    }

    fun onSlide(id: String, value: Float) {
        if (remote.state.value is ConnectionState.Connected) remote.slide(id, value)
    }

    fun onStripPositionChange(position: StripPosition) = preferences.setStripPosition(position)

    fun onHapticStrengthChange(strength: HapticStrength) = preferences.setHapticStrength(strength)

    fun onReleaseClickChange(enabled: Boolean) = preferences.setReleaseClick(enabled)

    private fun displayPrefs() = combine(preferences.stripPosition, preferences.hapticStrength, preferences.releaseClick) { position, strength, release ->
        RemoteDeckUiState(stripPosition = position, hapticStrength = strength, releaseClick = release)
    }

    private fun onPressResult(result: PressResult) {
        val feedback = if (result.ok) KeyFeedback.Success else KeyFeedback.Failure
        local.update {
            it.copy(
                keyFeedback = it.keyFeedback + (result.keyId to feedback),
                pressError = if (result.ok) it.pressError else result.message,
            )
        }
        viewModelScope.launch {
            delay(feedbackHoldMs)
            local.update { ui ->
                if (ui.keyFeedback[result.keyId] == feedback) ui.copy(keyFeedback = ui.keyFeedback - result.keyId) else ui
            }
        }
    }

    private fun startDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = viewModelScope.launch {
            local.update { it.copy(isSearching = true) }
            try {
                discovery.discover().collect { desktops -> local.update { it.copy(discovered = desktops) } }
            } finally {
                local.update { it.copy(isSearching = false) }
            }
        }
    }

    private fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
    }

    companion object {
        const val PAIRING_CODE_LENGTH = 6
        private const val FEEDBACK_HOLD_MS = 700L
        private const val STOP_TIMEOUT_MS = 5_000L

        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as MobiDeckApplication).container
                RemoteDeckViewModel(container.deckRemote, container.desktopDiscovery, container.pairingStore, container.deckPreferences)
            }
        }
    }
}

private fun ConnectionState.wantsDiscovery(): Boolean =
    this is ConnectionState.Idle || this is ConnectionState.Failed

internal fun ConnectionState.profileOrNull() = when (this) {
    is ConnectionState.Connected -> profile
    is ConnectionState.Reconnecting -> profile
    else -> null
}
