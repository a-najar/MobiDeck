package dev.youdroid.mobideck.data.remote

import kotlinx.coroutines.channels.ReceiveChannel
import okio.ByteString

/**
 * The one WebSocket [WebSocketDeckRemote] talks through. A port, so the transport is injected:
 * `KtorDeckSocketFactory` (ktorMain; any Ktor engine — Darwin on iOS, OkHttp on the desktop JVM) or, on
 * Android, `OkHttpDeckSocketFactory`, which exposes OkHttp's own outgoing queue to backpressure.
 *
 * Contract (mirrors OkHttp's `WebSocket`, which the deck protocol was built on):
 * - [events] starts with [DeckSocketEvent.Open] once the handshake succeeds, then carries messages
 *   in arrival order and ends with exactly one [DeckSocketEvent.Closed] (the peer closed the
 *   socket) or [DeckSocketEvent.Failed] (anything else). The channel is closed after that.
 * - [send] never blocks or suspends. Messages go out in the order the calls were made, from any
 *   thread. It returns false if the socket is closing or gone, or the outgoing queue is full.
 * - [queueSize] is the number of bytes accepted by [send] but not yet handed to the network.
 */
interface DeckSocket {
    val events: ReceiveChannel<DeckSocketEvent>

    fun send(text: String): Boolean

    fun send(bytes: ByteString): Boolean

    fun queueSize(): Long

    /** Starts a graceful close (or abandons a socket still connecting). Safe to call twice. */
    fun close(code: Int, reason: String?)
}

/** Opens one socket per call; each [DeckSocket] dials immediately. */
fun interface DeckSocketFactory {
    fun open(url: String): DeckSocket
}

sealed interface DeckSocketEvent {
    data object Open : DeckSocketEvent
    data class Text(val text: String) : DeckSocketEvent
    class Binary(val bytes: ByteString) : DeckSocketEvent
    data class Closed(val code: Int) : DeckSocketEvent
    data object Failed : DeckSocketEvent
}

/** Limits shared by every transport, matching OkHttp's `RealWebSocket`. */
internal object DeckSocketLimits {
    /** OkHttp refuses (and closes) once this much is waiting to be written. */
    const val MAX_QUEUE_BYTES = 16L * 1024 * 1024

    /** RFC 6455: "no status code was actually present" in a close frame. */
    const val NO_STATUS_CODE = 1005
}
