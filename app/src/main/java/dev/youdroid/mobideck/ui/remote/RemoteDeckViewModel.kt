package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.HapticStrength
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.youdroid.mobideck.MobiDeckApplication
import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckLocation
import dev.youdroid.mobideck.domain.remote.DeckNavigation
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyModifier
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.PointerButton
import dev.youdroid.mobideck.domain.remote.ShowPageHint
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.TouchStrip
import dev.youdroid.mobideck.domain.remote.StripPosition
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.domain.remote.parseManualAddress
import dev.youdroid.mobideck.domain.remote.PairingLinkFlow
import dev.youdroid.mobideck.domain.remote.PairingLinkResult
import dev.youdroid.mobideck.domain.remote.parsePairingLink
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
    // ---- v1.4 (data is wired; rendering lands with each track — see protocol/v1.4-plan.md) ----
    /** What the desktop advertised (ServerFeatures): gate gestures / profiles / trackpad UI on it. */
    val serverFeatures: Set<String> = emptySet(),
    /** Live / toggle overrides by key id (T1 renders them). */
    val keyStates: Map<String, KeyStateOverride> = emptyMap(),
    /** The desktop's profiles, or null (T6 renders the switcher). */
    val profiles: DeckProfiles? = null,
    /** Phone-side "Follow computer's app" preference (T3). */
    val followFrontmostApp: Boolean = true,
    /** Open folders, outermost first (T3). Empty = on a normal page. */
    val folderStack: List<String> = emptyList(),
    /** v1.4 (T6): a scanned pairing link waiting for the user's confirmation, or being paired. */
    val pairingLink: PairingLinkUi? = null,
)

class RemoteDeckViewModel(
    private val remote: DeckRemote,
    private val discovery: DesktopDiscovery,
    private val store: PairingStore,
    private val preferences: DeckPreferences,
    private val feedbackHoldMs: Long = FEEDBACK_HOLD_MS,
    private val pairingLinkFlow: PairingLinkFlow = PairingLinkFlow(remote, store),
) : ViewModel() {

    private val local = MutableStateFlow(RemoteDeckUiState())
    private var discoveryJob: Job? = null
    private var localNetworkReady = false
    private var deckTouched = false

    val state: StateFlow<RemoteDeckUiState> = combine(baseState(), v14State()) { ui, extra ->
        ui.copy(
            serverFeatures = extra.serverFeatures,
            keyStates = extra.keyStates,
            profiles = extra.profiles,
            followFrontmostApp = extra.followFrontmostApp,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), local.value.copy(
        stripPosition = preferences.stripPosition.value,
        hapticStrength = preferences.hapticStrength.value,
        releaseClick = preferences.releaseClick.value,
        followFrontmostApp = preferences.followFrontmostApp.value,
    ))

    private fun baseState() = combine(remote.state, remote.keyImages, remote.strip, displayPrefs(), local) { connection, images, strip, prefs, ui ->
        val profile = connection.profileOrNull()
        val pageCount = profile?.visiblePages?.size ?: 0
        ui.copy(
            connection = connection,
            keyImages = images,
            strip = strip,
            stripPosition = prefs.stripPosition,
            hapticStrength = prefs.hapticStrength,
            releaseClick = prefs.releaseClick,
            pageIndex = ui.pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
            // v1.4 (T3): never point at a folder the current layout doesn't have.
            folderStack = profile?.let { DeckNavigation.sanitize(it, ui.folderStack) }.orEmpty(),
        )
    }

    private data class V14Snapshot(
        val serverFeatures: Set<String>,
        val keyStates: Map<String, KeyStateOverride>,
        val profiles: DeckProfiles?,
        val followFrontmostApp: Boolean,
    )

    private fun v14State() = combine(remote.serverFeatures, remote.keyStates, remote.profiles, preferences.followFrontmostApp, ::V14Snapshot)

    init {
        viewModelScope.launch { remote.pressResults.collect(::onPressResult) }
        viewModelScope.launch { remote.showPageHints.collect(::onShowPageHint) }
        // v1.4 (T3): the folder stack is cleared on every new layout (and on disconnect).
        viewModelScope.launch {
            remote.state.map { it.profileOrNull() }.distinctUntilChanged().collect {
                local.update { ui -> ui.copy(folderStack = emptyList()) }
            }
        }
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
        if (navigateFrom(keyId)) return // v1.4: folder / back keys never reach the desktop
        local.update { it.copy(keyFeedback = it.keyFeedback + (keyId to KeyFeedback.Pending), pressError = null) }
        remote.press(keyId)
    }

    /** v1.4: a hold / double-tap the UI detected (T2 owns the gesture timing in the key grid). */
    fun onKeyGesture(keyId: String, gesture: KeyGesture) {
        if (gesture == KeyGesture.Tap) return onKeyPressed(keyId)
        if (remote.state.value !is ConnectionState.Connected) return
        local.update { it.copy(keyFeedback = it.keyFeedback + (keyId to KeyFeedback.Pending), pressError = null) }
        remote.press(keyId, gesture)
    }

    /** v1.4 folders (T3): open [pageId] on the phone; no press goes to the desktop. */
    fun onOpenFolder(pageId: String) {
        val profile = remote.state.value.profileOrNull() ?: return
        updateLocation { DeckNavigation.openFolder(profile, it, pageId) }
    }

    /** v1.4 folders (T3): back out of the current folder (also the system Back). */
    fun onFolderBack() = updateLocation(DeckNavigation::back)

    /** v1.4 follow-app (T3): the desktop suggests a page; jump unless the pref is off or a key is held. */
    private fun onShowPageHint(hint: ShowPageHint) {
        val profile = remote.state.value.profileOrNull() ?: return
        updateLocation { location ->
            DeckNavigation.followHint(profile, location, hint.pageId, preferences.followFrontmostApp.value, deckTouched) ?: location
        }
    }

    /** v1.4 (T3): a finger is on the deck (a key is held), so follow-app hints must not move it. */
    fun onDeckTouchChange(touching: Boolean) {
        deckTouched = touching
    }

    /** Folder / back keys (and the phone's own Back key) navigate here; false for every other key. */
    private fun navigateFrom(keyId: String): Boolean {
        val profile = remote.state.value.profileOrNull() ?: return false
        val current = local.value.let { DeckLocation(it.pageIndex, it.folderStack) }
        val next = DeckNavigation.navigate(profile, current, keyId) ?: return false
        updateLocation { next }
        return true
    }

    private fun updateLocation(transform: (DeckLocation) -> DeckLocation) = local.update { ui ->
        val next = transform(DeckLocation(ui.pageIndex, ui.folderStack))
        ui.copy(pageIndex = next.pageIndex, folderStack = next.folderStack)
    }

    fun onFollowFrontmostAppChange(enabled: Boolean) = preferences.setFollowFrontmostApp(enabled)

    /** v1.4 profiles (T6): switches the desktop's (global) active deck; the new layout follows. */
    fun onSelectProfile(profileId: String) {
        if (remote.state.value !is ConnectionState.Connected) return
        local.update { it.copy(pageIndex = 0) } // a different deck starts on its first page
        remote.selectProfile(profileId)
    }

    // ---- v1.4 QR pairing link (T6). Never pairs without the user's tap on "Pair". ----
    private var pairingLinkJob: Job? = null

    /** A `mobideck://pair` link arrived (deep link). Malformed links are ignored. */
    fun onPairingLink(uri: String) {
        val link = parsePairingLink(uri) ?: return
        pairingLinkJob?.cancel()
        local.update { it.copy(pairingLink = PairingLinkUi(link, PairingLinkStep.Confirm)) }
    }

    /** The user confirmed the desktop's name and addresses. */
    fun onConfirmPairingLink() {
        val pending = local.value.pairingLink ?: return
        if (pending.step == PairingLinkStep.Pairing) return
        local.update { it.copy(pairingLink = pending.copy(step = PairingLinkStep.Pairing, error = null)) }
        pairingLinkJob = viewModelScope.launch {
            val result = pairingLinkFlow.pair(pending.link)
            local.update { ui ->
                when {
                    ui.pairingLink?.link != pending.link -> ui // replaced or dismissed meanwhile
                    result == PairingLinkResult.Paired -> ui.copy(pairingLink = null, pageIndex = 0)
                    else -> ui.copy(pairingLink = pending.copy(step = PairingLinkStep.Confirm, error = result))
                }
            }
        }
    }

    fun onDismissPairingLink() {
        val pending = local.value.pairingLink ?: return
        pairingLinkJob?.cancel()
        pairingLinkJob = null
        local.update { it.copy(pairingLink = null) }
        if (pending.step == PairingLinkStep.Pairing) remote.disconnect()
    }

    // v1.4 trackpad & keyboard mode (T5). Thin pass-throughs; the remote gates them on the features.
    fun onPointerMove(dx: Float, dy: Float) = remote.movePointer(dx, dy)

    fun onScroll(dx: Float, dy: Float) = remote.scroll(dx, dy)

    fun onClick(button: PointerButton, state: ClickState = ClickState.Click) = remote.click(button, state)

    fun onTypeText(text: String) = remote.typeText(text)

    fun onTypeKey(key: String, modifiers: Set<KeyModifier> = emptySet()) = remote.typeKey(key, modifiers)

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
