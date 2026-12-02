package dev.youdroid.mobideck.domain.remote

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The link to one desktop companion. Implementations own reconnect and pairing persistence. */
interface DeckRemote {
    val state: StateFlow<ConnectionState>
    val pressResults: Flow<PressResult>

    /** Verified key pictures by SHA-256, for the keys of the current profile that have one. */
    val keyImages: StateFlow<Map<String, ByteArray>>

    /** The Touch Bar–style strip, or null when the desktop doesn't send one (older companions). */
    val strip: StateFlow<TouchStrip?>

    // ---- v1.4 (PROTOCOL.md "v1.4") ----

    /** What the connected desktop advertised ([ServerFeatures]); empty when disconnected or older. */
    val serverFeatures: StateFlow<Set<String>>

    /** Live/toggle overrides by key id for the current layout; cleared on every layout and on disconnect. */
    val keyStates: StateFlow<Map<String, KeyStateOverride>>

    /** `showPage` hints (no replay): the frontmost app changed on the computer. */
    val showPageHints: Flow<ShowPageHint>

    /** The desktop's profiles, or null when it has none (older companion). */
    val profiles: StateFlow<DeckProfiles?>

    /** Moves a strip slider to [value] (0..1). Throttled internally; the final value always goes out. */
    fun slide(id: String, value: Float)

    /** Connects with a saved token, or moves to [ConnectionState.NeedsPairing] if there is none. */
    fun connect(endpoint: DesktopEndpoint)

    /** Pairs with the endpoint currently in [ConnectionState.NeedsPairing]. */
    fun pair(code: String)

    /**
     * Fire-and-forget; the answer arrives on [pressResults]. Ignored unless connected. A non-tap
     * [gesture] is only sent when the desktop advertises `gestures` (else it fails locally).
     */
    fun press(keyId: String, gesture: KeyGesture = KeyGesture.Tap)

    /** v1.4: switch the desktop's active profile (feature `profiles`); the new layout follows. */
    fun selectProfile(profileId: String)

    /** v1.4 trackpad (feature `pointer`): relative move in logical px. Callers coalesce to ≤ 60/s. */
    fun movePointer(dx: Float, dy: Float)

    /** v1.4 (feature `pointer`): dy > 0 scrolls towards the end of the document. */
    fun scroll(dx: Float, dy: Float)

    /** v1.4 (feature `pointer`). */
    fun click(button: PointerButton, state: ClickState = ClickState.Click)

    /** v1.4 keyboard (feature `keyboard`): 1..256 chars, no control characters but newline/tab. */
    fun typeText(text: String)

    /** v1.4 (feature `keyboard`): one key name from [RemoteInputRules.TYPE_KEY_NAMES]. */
    fun typeKey(key: String, modifiers: Set<KeyModifier> = emptySet())

    // ---- v1.5 camera (PROTOCOL.md "v1.5") ----

    /** What the Mac wants from this phone's camera; [CameraDemand.NONE] when disconnected. */
    val cameraDemand: StateFlow<CameraDemand>

    /** Tells the desktop this phone started / stopped streaming (feature `camera`; ignored otherwise). */
    fun setCameraStreaming(streaming: Boolean, facing: CameraFacing)

    /**
     * Sends one JPEG frame as a binary message. Safe from any thread. False (frame dropped) unless
     * connected, streaming, wanted by the Mac, within [WebcamRules] and the socket isn't backed up.
     */
    fun sendCameraFrame(jpeg: ByteArray): Boolean

    fun disconnect()

    // ---- v1.6 relay (protocol/v1.6-plan.md) ----

    /** The raw relay channel of this connection, or null for links that can't relay (fakes, older builds). */
    val relay: RelayLink? get() = null
}

/** Finds companions on the local network. The flow is cold: discovery runs while collected. */
interface DesktopDiscovery {
    fun discover(): Flow<DiscoveryState>
}

/** What a running browse reports. */
sealed interface DiscoveryState {
    /** Browsing; [desktops] are the companions resolved so far (empty until one answers). */
    data class Browsing(val desktops: List<DesktopEndpoint>) : DiscoveryState

    /**
     * The OS refuses this app access to the local network (iOS: the Local Network switch is off).
     * Only the user can fix it, in Settings; the browse keeps waiting and reports [Browsing] again
     * once access comes back.
     */
    data object LocalNetworkDenied : DiscoveryState
}

/**
 * Content-addressed store for key pictures. Entries never go stale (a changed picture has a
 * new hash), so there is no invalidation — only eviction by the OS when space is tight.
 */
interface KeyImageCache {
    fun get(hash: String): ByteArray?
    fun put(hash: String, bytes: ByteArray)
}

/** Device identity and per-desktop tokens. Tokens are secrets: never log or back them up. */
interface PairingStore {
    val deviceId: String
    fun tokenFor(endpoint: DesktopEndpoint): String?

    /** Stores the token and remembers the computer as the most recently connected one. */
    fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String)

    /** Remembers the computer (address, name, server id) as the most recently connected one. */
    fun rememberServer(endpoint: DesktopEndpoint, serverId: String)

    /** Drops the token and the remembered entry: the computer won't reconnect on launch. */
    fun forget(endpoint: DesktopEndpoint)

    /** v1.6: every computer this phone was connected to, most recent first (each with its server id). */
    fun rememberedComputers(): List<DesktopEndpoint>
}

/** Phone-side display preferences that survive restarts. */
interface DeckPreferences {
    val stripPosition: kotlinx.coroutines.flow.StateFlow<StripPosition>
    fun setStripPosition(position: StripPosition)
    val hapticStrength: kotlinx.coroutines.flow.StateFlow<HapticStrength>
    fun setHapticStrength(strength: HapticStrength)
    /** Mechanical switches click twice: on the way down and on the way back up. */
    val releaseClick: kotlinx.coroutines.flow.StateFlow<Boolean>
    fun setReleaseClick(enabled: Boolean)
    /** v1.4: jump to the page the desktop suggests for its frontmost app (`showPage`). Default on. */
    val followFrontmostApp: kotlinx.coroutines.flow.StateFlow<Boolean>
    fun setFollowFrontmostApp(enabled: Boolean)
}
