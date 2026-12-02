package dev.youdroid.mobideck.domain.remote

/** A desktop running MobiDeck Companion, found by mDNS or typed in by the user. */
data class DesktopEndpoint(
    val host: String,
    val port: Int,
    /** Display name; for a manual entry this is the address itself. */
    val name: String,
    /** Known when discovered via mDNS (TXT `id`); null for manual entries until first welcome. */
    val serverId: String? = null,
) {
    val address: String get() = "$host:$port"
}

/** The key layout the desktop sends. Actions stay on the desktop — the phone only renders. */
data class RemoteProfile(
    val name: String,
    val columns: Int,
    val rows: Int,
    val pages: List<RemotePage>,
    /** v1.4: the desktop's active profile id, when it has profiles. */
    val id: String? = null,
) {
    val slotCount: Int get() = columns * rows

    /** v1.4: the pages of the normal swipe (folder pages are reached through folder keys). */
    val visiblePages: List<RemotePage> get() = pages.filterNot { it.hidden }

    fun pageById(id: String): RemotePage? = pages.firstOrNull { it.id == id }
}

data class RemotePage(
    val id: String,
    val name: String,
    val keys: List<RemoteKey>,
    /** v1.4: a folder page — not in the page swipe / indicator. */
    val hidden: Boolean = false,
) {
    /** Keys indexed by slot; empty slots are null. */
    fun keyAt(slot: Int): RemoteKey? = keys.firstOrNull { it.slot == slot }
}

data class RemoteKey(
    val id: String,
    val slot: Int,
    val label: String,
    val glyph: String?,
    /** 0xRRGGBB, or null for the theme default. */
    val backgroundRgb: Int?,
    val foregroundRgb: Int?,
    /** SHA-256 of the key's picture (an app icon or user image), or null for glyph/label only. */
    val imageHash: String? = null,
    /**
     * PROTOCOL v1.3 named icon (`^[a-z0-9-]{1,32}$`), drawn by the client in its own monochrome
     * style. May be a name this build doesn't know; the UI then falls back to [glyph] / [label].
     */
    val iconName: String? = null,
    /** v1.4: an on/off key; render it off until a [KeyStateOverride] says on. */
    val isToggle: Boolean = false,
    /** v1.4: extra gestures the key reacts to (tap is implied). Only these may be sent for it. */
    val gestures: Set<KeyGesture> = emptySet(),
    /** v1.4: tapping opens this (hidden) page on the phone — no press is sent. */
    val folderPageId: String? = null,
    /** v1.4: tapping returns from the current folder on the phone — no press is sent. */
    val isBack: Boolean = false,
) {
    /** v1.4: folder and back keys navigate on the phone and never reach the desktop. */
    val isNavigation: Boolean get() = folderPageId != null || isBack
}

data class PressResult(val keyId: String, val ok: Boolean, val message: String?)

/** Why the desktop refused us. Each maps to a protocol error code. */
enum class PairingProblem { WrongCode, TooManyAttempts, PairingRevoked }

enum class ConnectionFailure { Unreachable, UnsupportedVersion, ProtocolError }

sealed interface ConnectionState {
    data object Idle : ConnectionState
    data class Connecting(val endpoint: DesktopEndpoint) : ConnectionState

    /** No valid token for this desktop: the user must type the code it shows. */
    data class NeedsPairing(val endpoint: DesktopEndpoint, val problem: PairingProblem?) : ConnectionState
    data class Connected(val endpoint: DesktopEndpoint, val serverName: String, val profile: RemoteProfile) : ConnectionState

    /** Link dropped after we were connected; retrying with back-off. Keys are shown but disabled. */
    data class Reconnecting(
        val endpoint: DesktopEndpoint,
        val serverName: String,
        val profile: RemoteProfile,
        val attempt: Int,
    ) : ConnectionState
    data class Failed(val endpoint: DesktopEndpoint, val failure: ConnectionFailure) : ConnectionState
}
