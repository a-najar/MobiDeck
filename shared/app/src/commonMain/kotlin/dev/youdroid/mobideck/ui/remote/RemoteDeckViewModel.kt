package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.HapticStrength
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.youdroid.mobideck.di.AppContainer
import dev.youdroid.mobideck.di.appContainer
import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.Computer
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ComputerSession
import dev.youdroid.mobideck.domain.remote.ConnectOutcome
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
import dev.youdroid.mobideck.domain.remote.DiscoveryState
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
    /**
     * The OS refused local-network access while browsing (iOS Local Network switch). The route
     * shows the same explainer as a missing permission, with a way to Settings.
     */
    val localNetworkBlocked: Boolean = false,
    /** The user chose "Enter an address" on the blocked explainer: show the connect screen anyway. */
    val localNetworkBlockDismissed: Boolean = false,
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
    // ---- v1.6: several computers ----
    /** One rail tab per computer, in the order they were added. */
    val computers: List<Computer> = emptyList(),
    /** The computer whose deck is showing; keys, strip, trackpad and webcam act on it. */
    val activeComputerId: String? = null,
    /** The "+" overlay (nearby list, address, QR) is open over the deck. */
    val addingComputer: Boolean = false,
    /** The last connect attempt was refused because three computers are already connected. */
    val computerLimitReached: Boolean = false,
) {
    /** The deck (rail + keys) shows once any computer has a deck; otherwise the connect flow does. */
    val showsDeck: Boolean get() = computers.any { it.hasDeck }

    /**
     * The full-screen "Local network is off" explainer shows. Never over a deck (the "+" overlay just
     * finds nothing nearby), a pairing link waiting for confirmation, or once the user chose to enter
     * an address instead (a VPN address can still work).
     */
    val explainsLocalNetworkBlock: Boolean
        get() = localNetworkBlocked && !localNetworkBlockDismissed && pairingLink == null && !showsDeck
}

class RemoteDeckViewModel(
    private val connections: ComputerConnections,
    private val discovery: DesktopDiscovery,
    private val store: PairingStore,
    private val preferences: DeckPreferences,
    private val feedbackHoldMs: Long = FEEDBACK_HOLD_MS,
    private val pairingLinkFlow: (DeckRemote) -> PairingLinkFlow = { PairingLinkFlow(it, store) },
) : ViewModel() {

    /** The active computer's remote: everything the deck does goes to the computer showing. */
    private val remote: DeckRemote = connections.active
    private val local = MutableStateFlow(RemoteDeckUiState())
    /** Each computer's page, so switching tabs comes back to where you were. */
    private val pageByComputer = HashMap<String, Int>()
    private var discoveryJob: Job? = null
    private var localNetworkReady = false
    private var deckTouched = false

    val state: StateFlow<RemoteDeckUiState> = combine(baseState(), v14State(), computerState()) { ui, extra, computers ->
        ui.copy(
            serverFeatures = extra.serverFeatures,
            keyStates = extra.keyStates,
            profiles = extra.profiles,
            followFrontmostApp = extra.followFrontmostApp,
            computers = computers.first,
            activeComputerId = computers.second,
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

    private fun computerState() = combine(connections.computers, connections.activeSession.map { it?.id }, ::Pair)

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
            combine(remote.state.map { it.wantsDiscovery() }, local.map { it.addingComputer }) { idle, adding -> idle || adding }
                .distinctUntilChanged()
                .collect { wanted -> if (wanted && localNetworkReady) startDiscovery() else stopDiscovery() }
        }
    }

    /** Called once the local-network permission is granted (or not needed on this OS). */
    fun onLocalNetworkReady() {
        if (localNetworkReady) return
        localNetworkReady = true
        if (discoveryWanted()) startDiscovery()
        // v1.6: every remembered computer reconnects (up to three); the most recent one shows.
        if (connections.isEmpty) changeActive(connections::reconnectRemembered)
    }

    fun onRefreshDiscovery() {
        if (localNetworkReady) startDiscovery()
    }

    /**
     * Browses again after the OS refused local-network access (the user may have just allowed it
     * in Settings). Does nothing otherwise, so it is safe to call on every return to the app.
     */
    fun onRetryLocalNetwork() {
        // Only while a browse is wanted: a retry must not start one on the deck (it would run until the connection changes).
        if (local.value.localNetworkBlocked && discoveryWanted()) onRefreshDiscovery()
    }

    /** "Enter an address" on the blocked explainer: the connect screen, without the nearby list. */
    fun onDismissLocalNetworkBlock() = local.update { it.copy(localNetworkBlockDismissed = true) }

    /** Connects (or switches) to [endpoint] without dropping the other computers. */
    fun onConnect(endpoint: DesktopEndpoint) {
        var outcome: ConnectOutcome = ConnectOutcome.Full
        changeActive { outcome = connections.connect(endpoint) }
        local.update {
            if (outcome == ConnectOutcome.Full) it.copy(computerLimitReached = true)
            else it.copy(computerLimitReached = false, addingComputer = false)
        }
    }

    fun onManualAddressChange(text: String) = local.update { it.copy(manualAddress = text, manualAddressInvalid = false) }

    fun onConnectManual() {
        val endpoint = parseManualAddress(local.value.manualAddress)
        if (endpoint == null) local.update { it.copy(manualAddressInvalid = true) } else onConnect(endpoint)
    }

    // ---- v1.6 computer tabs ----

    fun onSwitchComputer(id: String) = changeActive { connections.switchTo(id) }

    /** Long-press → Disconnect: the tab goes away; the pairing stays, so it reconnects on next launch. */
    fun onDisconnectComputer(id: String) {
        pageByComputer.remove(id)
        changeActive { connections.disconnect(id) }
    }

    /** Long-press → Forget: the tab goes away and the token is deleted. Pairing again needs a code. */
    fun onForgetComputer(id: String) {
        pageByComputer.remove(id)
        changeActive { connections.forget(id) }
    }

    /** The rail's "+": the connect screen over the deck, keeping every connection. */
    fun onAddComputer() = local.update { it.copy(addingComputer = true, computerLimitReached = false, manualAddressInvalid = false) }

    fun onCloseAddComputer() = local.update { it.copy(addingComputer = false, computerLimitReached = false) }

    /** Runs [change] and, if the active computer changed, restores that computer's page. */
    private fun changeActive(change: () -> Unit) {
        val before = connections.activeSession.value?.id
        before?.let { pageByComputer[it] = local.value.pageIndex }
        change()
        val after = connections.activeSession.value?.id
        if (after == before) return
        local.update {
            it.copy(
                pageIndex = after?.let(pageByComputer::get) ?: 0,
                folderStack = emptyList(),
                keyFeedback = emptyMap(),
                pressError = null,
                pairingCode = "",
            )
        }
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

    /** Leave the active computer (or cancel connecting / pairing to it); another tab takes over if there is one. */
    fun onDisconnect() {
        local.update { it.copy(pairingCode = "", keyFeedback = emptyMap(), pressError = null) }
        connections.activeSession.value?.id?.let(::onDisconnectComputer)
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
        local.update { it.copy(pairingLink = PairingLinkUi(link, PairingLinkStep.Confirm), addingComputer = false) }
    }

    /** The user confirmed the desktop's name and addresses. Pairs on a new tab; the others stay connected. */
    fun onConfirmPairingLink() {
        val pending = local.value.pairingLink ?: return
        if (pending.step == PairingLinkStep.Pairing) return
        var opened: ComputerSession? = null
        changeActive { opened = connections.open() }
        val session = opened ?: return local.update {
            it.copy(pairingLink = pending.copy(error = PairingLinkResult.TooManyComputers))
        }
        pairingSessionId = session.id
        local.update { it.copy(pairingLink = pending.copy(step = PairingLinkStep.Pairing, error = null)) }
        pairingLinkJob = viewModelScope.launch {
            val result = pairingLinkFlow(session.remote).pair(pending.link)
            pairingSessionId = null
            if (result == PairingLinkResult.Paired) {
                connections.dropDuplicatesOf(session.id, pending.link.serverId)
            } else {
                changeActive { connections.disconnect(session.id) }
            }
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
        local.value.pairingLink ?: return
        pairingLinkJob?.cancel()
        pairingLinkJob = null
        local.update { it.copy(pairingLink = null) }
        pairingSessionId?.let { id -> changeActive { connections.disconnect(id) } }
        pairingSessionId = null
    }

    /** The tab a running QR pairing uses; removed again if the pairing is dismissed or fails. */
    private var pairingSessionId: String? = null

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
                discovery.discover().collect { update -> local.update { it.withDiscovery(update) } }
            } finally {
                local.update { it.copy(isSearching = false) }
            }
        }
    }

    private fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        // No browse, no refusal to explain: a stale flag would hide a working deck or connect screen.
        local.update { it.copy(localNetworkBlocked = false, localNetworkBlockDismissed = false) }
    }

    private fun discoveryWanted(): Boolean = remote.state.value.wantsDiscovery() || local.value.addingComputer

    companion object {
        const val PAIRING_CODE_LENGTH = 6
        private const val FEEDBACK_HOLD_MS = 700L
        private const val STOP_TIMEOUT_MS = 5_000L

        /** Uses the process-wide container (Android: the Application; iOS: `IosAppContainer`). */
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { create(appContainer()) }
        }

        /** For hosts that hold their [AppContainer] explicitly. */
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { create(container) }
        }

        private fun create(container: AppContainer) =
            RemoteDeckViewModel(container.connections, container.desktopDiscovery, container.pairingStore, container.deckPreferences)
    }
}

/** A refusal stays until a browse works again, so the explainer doesn't flicker while retrying. */
private fun RemoteDeckUiState.withDiscovery(update: DiscoveryState): RemoteDeckUiState = when (update) {
    is DiscoveryState.Browsing -> copy(discovered = update.desktops, localNetworkBlocked = false, localNetworkBlockDismissed = false)
    DiscoveryState.LocalNetworkDenied -> copy(discovered = emptyList(), localNetworkBlocked = true)
}

private fun ConnectionState.wantsDiscovery(): Boolean =
    this is ConnectionState.Idle || this is ConnectionState.Failed

internal fun ConnectionState.profileOrNull() = when (this) {
    is ConnectionState.Connected -> profile
    is ConnectionState.Reconnecting -> profile
    else -> null
}
