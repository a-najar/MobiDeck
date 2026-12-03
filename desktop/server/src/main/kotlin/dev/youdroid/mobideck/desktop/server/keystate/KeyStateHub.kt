package dev.youdroid.mobideck.desktop.server.keystate

import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.WireKeyState

/**
 * v1.4 key state: the one place every provider (live keys, toggles, meeting state; clipboard
 * previews in phase 4) writes key overrides to, and the sessions read them from. Port of
 * `KeyStateHub` in desktop-companion/src/keystate/hub.ts.
 *
 * Contract (as in the reference):
 * - [set] replaces each listed key's override as a whole (PROTOCOL.md "Replacement rule"); an entry
 *   with only `id` clears it. Values are normalised (truncation, clamping) on the way in.
 * - Broadcasts are coalesced to at most [MAX_KEY_STATE_MESSAGES_PER_SECOND] messages per second,
 *   latest wins per key, at most [MAX_KEY_STATES_PER_MESSAGE] keys per message.
 * - Override images (now-playing artwork) are held for as long as an override references them, so
 *   `getImage` can serve them ([imageBytes]).
 */
interface KeyStateHub {
    /** Replaces the override of each listed key (an entry with only `id` clears it). */
    fun set(updates: List<KeyStateUpdate>)

    /** Clears every override (a provider stopped); phones get the change like any other. */
    fun clearAll()

    /** Current overrides, optionally only for [keyIds] (the keys of the current layout). */
    fun snapshot(keyIds: Set<String>? = null): List<WireKeyState>

    /** The messages to send after a layout: the first says `replace: true`; empty when there are none. */
    fun snapshotMessages(keyIds: Set<String>? = null): List<ServerMessage.KeyState>

    /** Bytes of an image referenced by a current override. */
    fun imageBytes(hash: String): ByteArray?

    /** Every coalesced broadcast; the returned handle unsubscribes. */
    fun subscribe(listener: (ServerMessage.KeyState) -> Unit): AutoCloseable

    fun close()

    companion object {
        const val MAX_KEY_STATES_PER_MESSAGE = 128
        const val MAX_KEY_STATE_MESSAGES_PER_SECOND = 10
        const val MAX_KEY_STATE_TEXT = 24
    }
}

/** One provider write: the override plus, optionally, the PNG whose hash is [WireKeyState.image]. */
class KeyStateUpdate(val state: WireKeyState, val imageBytes: ByteArray? = null) {
    val id: String get() = state.id

    override fun equals(other: Any?): Boolean =
        other is KeyStateUpdate && other.state == state && (other.imageBytes?.contentEquals(imageBytes) ?: (imageBytes == null))

    override fun hashCode(): Int = 31 * state.hashCode() + (imageBytes?.contentHashCode() ?: 0)

    override fun toString(): String = "KeyStateUpdate($state${imageBytes?.let { ", ${it.size} bytes" } ?: ""})"

    companion object {
        /** The entry that clears [id]'s override. */
        fun clear(id: String) = KeyStateUpdate(WireKeyState(id))
    }
}
