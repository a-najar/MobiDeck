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

    /** Moves a strip slider to [value] (0..1). Throttled internally; the final value always goes out. */
    fun slide(id: String, value: Float)

    /** Connects with a saved token, or moves to [ConnectionState.NeedsPairing] if there is none. */
    fun connect(endpoint: DesktopEndpoint)

    /** Pairs with the endpoint currently in [ConnectionState.NeedsPairing]. */
    fun pair(code: String)

    /** Fire-and-forget; the answer arrives on [pressResults]. Ignored unless connected. */
    fun press(keyId: String)

    fun disconnect()
}

/** Finds companions on the local network. The flow is cold: discovery runs while collected. */
interface DesktopDiscovery {
    fun discover(): Flow<List<DesktopEndpoint>>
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
    fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String)
    fun rememberServer(endpoint: DesktopEndpoint, serverId: String)
    fun forget(endpoint: DesktopEndpoint)
    fun lastEndpoint(): DesktopEndpoint?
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
}
