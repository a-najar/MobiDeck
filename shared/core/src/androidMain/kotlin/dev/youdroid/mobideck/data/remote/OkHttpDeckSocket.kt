package dev.youdroid.mobideck.data.remote

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Android transport: OkHttp's WebSocket directly. Unlike Ktor's OkHttp engine it exposes
 * OkHttp's real outgoing queue ([WebSocket.queueSize]), which webcam frame dropping and relay
 * flow control depend on — through Ktor that queue is invisible and would grow unbounded.
 */
class OkHttpDeckSocketFactory(private val client: OkHttpClient) : DeckSocketFactory {
    override fun open(url: String): DeckSocket = OkHttpDeckSocket(client, url)
}

private class OkHttpDeckSocket(client: OkHttpClient, url: String) : DeckSocket {
    private val mutableEvents = Channel<DeckSocketEvent>(Channel.UNLIMITED)
    override val events: ReceiveChannel<DeckSocketEvent> = mutableEvents

    private val socket: WebSocket = client.newWebSocket(Request.Builder().url(url).build(), ChannelListener(mutableEvents))

    override fun send(text: String): Boolean = socket.send(text)

    override fun send(bytes: ByteString): Boolean = socket.send(bytes)

    override fun queueSize(): Long = socket.queueSize()

    override fun close(code: Int, reason: String?) {
        socket.close(code, reason)
    }
}

private class ChannelListener(private val events: Channel<DeckSocketEvent>) : WebSocketListener() {
    override fun onOpen(webSocket: WebSocket, response: Response) {
        events.trySend(DeckSocketEvent.Open)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        events.trySend(DeckSocketEvent.Text(text))
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        events.trySend(DeckSocketEvent.Binary(bytes))
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code, null) // acknowledge so OkHttp reaches onClosed promptly
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        events.trySend(DeckSocketEvent.Closed(code))
        events.close()
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        events.trySend(DeckSocketEvent.Failed)
        events.close()
    }
}

/**
 * Android entry point with the app's existing signature: the remote over [OkHttpDeckSocketFactory],
 * key-image disk I/O on [Dispatchers.IO].
 */
@Suppress("FunctionName") // factory named after the type it builds
fun WebSocketDeckRemote(
    client: OkHttpClient,
    store: dev.youdroid.mobideck.domain.remote.PairingStore,
    deviceName: String,
    scope: CoroutineScope,
    imageCache: dev.youdroid.mobideck.domain.remote.KeyImageCache,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    reconnectDelaysMs: List<Long> = WebSocketDeckRemote.DEFAULT_RECONNECT_DELAYS_MS,
): WebSocketDeckRemote = WebSocketDeckRemote(
    sockets = OkHttpDeckSocketFactory(client),
    store = store,
    deviceName = deviceName,
    scope = scope,
    imageCache = imageCache,
    ioDispatcher = ioDispatcher,
    reconnectDelaysMs = reconnectDelaysMs,
)
