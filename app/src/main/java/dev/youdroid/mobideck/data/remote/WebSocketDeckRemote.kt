package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.ConnectionFailure
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.PairingProblem
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.TouchStrip
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * [DeckRemote] over an OkHttp WebSocket (protocol v1).
 *
 * Threading: [scope] must be single-threaded (the app uses `Dispatchers.Main.immediate`).
 * OkHttp callbacks only push into a channel; all state changes happen in the session
 * coroutine, so cancelling a session from [connect]/[disconnect] can never race with it.
 */
class WebSocketDeckRemote(
    private val client: OkHttpClient,
    private val store: PairingStore,
    private val deviceName: String,
    private val scope: CoroutineScope,
    private val imageCache: KeyImageCache,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
) : DeckRemote {

    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val mutablePressResults = MutableSharedFlow<PressResult>(extraBufferCapacity = PRESS_BUFFER)
    override val pressResults: Flow<PressResult> = mutablePressResults.asSharedFlow()

    private val mutableStrip = MutableStateFlow<TouchStrip?>(null)
    override val strip: StateFlow<TouchStrip?> = mutableStrip.asStateFlow()

    private val mutableKeyImages = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    override val keyImages: StateFlow<Map<String, ByteArray>> = mutableKeyImages.asStateFlow()

    private var session: Job? = null
    @Volatile private var activeSocket: WebSocket? = null
    private val requestCounter = AtomicLong()

    override fun connect(endpoint: DesktopEndpoint) = startSession(endpoint, pairingCode = null)

    override fun pair(code: String) {
        val endpoint = (mutableState.value as? ConnectionState.NeedsPairing)?.endpoint ?: return
        startSession(endpoint, code)
    }

    override fun press(keyId: String) {
        if (mutableState.value !is ConnectionState.Connected) return
        val message = ClientMessage.Press(keyId = keyId, requestId = "r-${requestCounter.incrementAndGet()}")
        val sent = activeSocket?.send(RemoteProtocol.encode(message)) ?: false
        if (!sent) mutablePressResults.tryEmit(PressResult(keyId, ok = false, message = null))
    }

    override fun slide(id: String, value: Float) {
        scope.launch { sendSlideThrottled(id, value.coerceIn(0f, 1f)) }
    }

    // PROTOCOL.md v1.2: ≤ 20 slides/s per slider, and the last value is always delivered.
    private val slideLastSentAt = HashMap<String, Long>()
    private val slidePending = HashMap<String, Float>()
    private val slideFlush = HashMap<String, Job>()

    private fun sendSlideThrottled(id: String, value: Float) {
        if (mutableState.value !is ConnectionState.Connected) return
        mutableStrip.update { it?.withSliderValue(id, value) } // optimistic: no snap-back while the echo is in flight
        val now = nowMs()
        val last = slideLastSentAt[id]
        if (last == null || now - last >= SLIDE_INTERVAL_MS) {
            sendSlide(id, value)
            return
        }
        slidePending[id] = value
        if (slideFlush[id]?.isActive == true) return
        slideFlush[id] = scope.launch {
            delay(SLIDE_INTERVAL_MS - (now - last))
            slidePending.remove(id)?.let { sendSlide(id, it) }
        }
    }

    private fun sendSlide(id: String, value: Float) {
        slideLastSentAt[id] = nowMs()
        activeSocket?.send(RemoteProtocol.encode(ClientMessage.Slide(id, value)))
    }

    private fun nowMs(): Long = System.nanoTime() / NANOS_PER_MS

    override fun disconnect() {
        session?.cancel()
        session = null
        mutableStrip.value = null
        mutableKeyImages.value = emptyMap()
        mutableState.value = ConnectionState.Idle
    }

    private fun startSession(endpoint: DesktopEndpoint, pairingCode: String?) {
        session?.cancel()
        session = scope.launch { runSession(endpoint, pairingCode) }
    }

    /** Connects, then keeps reconnecting with back-off for as long as the desktop accepts us. */
    private suspend fun runSession(endpoint: DesktopEndpoint, pairingCode: String?) {
        var code = pairingCode
        var lastConnected: ConnectionState.Connected? = null
        var attempt = 0
        while (true) {
            val auth = authMessage(endpoint, code) ?: run {
                mutableState.value = ConnectionState.NeedsPairing(endpoint, problem = null)
                return
            }
            code = null // a pairing code is single-use; reconnects use the token it earned
            mutableState.value = lastConnected
                ?.let { ConnectionState.Reconnecting(it.endpoint, it.serverName, it.profile, attempt) }
                ?: ConnectionState.Connecting(endpoint)

            val outcome = runSocket(endpoint, auth) { connected ->
                lastConnected = connected
                attempt = 0
            }
            when (outcome) {
                is SocketOutcome.Rejected -> return reject(endpoint, outcome.errorCode)
                SocketOutcome.Dropped -> {
                    if (lastConnected == null) {
                        mutableState.value = ConnectionState.Failed(endpoint, ConnectionFailure.Unreachable)
                        return
                    }
                    delay(reconnectDelaysMs[attempt.coerceAtMost(reconnectDelaysMs.lastIndex)])
                    attempt++
                }
            }
        }
    }

    private fun authMessage(endpoint: DesktopEndpoint, code: String?): ClientMessage? = when {
        code != null -> ClientMessage.Pair(RemoteProtocol.VERSION, store.deviceId, deviceName, code)
        else -> store.tokenFor(endpoint)?.let { token ->
            ClientMessage.Hello(RemoteProtocol.VERSION, store.deviceId, deviceName, token)
        }
    }

    private suspend fun runSocket(
        endpoint: DesktopEndpoint,
        auth: ClientMessage,
        onConnected: (ConnectionState.Connected) -> Unit,
    ): SocketOutcome {
        val events = Channel<SocketEvent>(Channel.UNLIMITED)
        val request = Request.Builder().url("ws://${endpoint.host}:${endpoint.port}/").build()
        val socket = client.newWebSocket(request, ChannelListener(events))
        var resolved = endpoint
        var serverName = endpoint.name
        var rejection: String? = null
        var authenticated = false
        val images = ImageSync(socket, CoroutineScope(currentCoroutineContext()))
        try {
            for (event in events) {
                when (event) {
                    SocketEvent.Open -> {
                        activeSocket = socket
                        socket.send(RemoteProtocol.encode(auth))
                    }
                    is SocketEvent.Text -> when (val message = RemoteProtocol.decode(event.text)) {
                        is ServerMessage.Welcome -> {
                            authenticated = true
                            serverName = message.serverName
                            resolved = endpoint.copy(serverId = message.serverId)
                            val token = message.token
                            if (token != null) store.saveToken(endpoint, message.serverId, token)
                            else store.rememberServer(endpoint, message.serverId)
                        }
                        is ServerMessage.Layout -> {
                            val connected = ConnectionState.Connected(resolved, serverName, message.profile.toDomain())
                            mutableState.value = connected
                            onConnected(connected)
                            images.onProfile(connected.profile)
                        }
                        is ServerMessage.PressResultDto ->
                            mutablePressResults.tryEmit(PressResult(message.keyId, message.ok, message.message))
                        is ServerMessage.Error ->
                            if (message.code in SESSION_ENDING_ERRORS || (!authenticated && message.code == "BAD_MESSAGE")) {
                                rejection = message.code
                            }
                        is ServerMessage.Image -> images.onImage(message)
                        is ServerMessage.Strip -> {
                            val strip = message.toDomain()
                            mutableStrip.value = strip
                            images.onStrip(strip)
                        }
                        is ServerMessage.SliderValue ->
                            mutableStrip.update { it?.withSliderValue(message.id, message.clampedValue()) }
                        null -> Unit // unknown message from a newer companion: ignore
                    }
                    is SocketEvent.Closed ->
                        return outcomeOf(rejection ?: RemoteProtocol.errorCodeForClose(event.code))
                    SocketEvent.Failed -> return outcomeOf(rejection)
                }
            }
            return SocketOutcome.Dropped
        } finally {
            if (activeSocket === socket) activeSocket = null
            socket.close(NORMAL_CLOSURE, null)
        }
    }

    /**
     * Keeps [keyImages] in step with the current profile for one socket: disk cache first,
     * then `getImage` for anything missing (once per hash per connection). Only pictures whose
     * bytes match the hash the layout announced are ever published.
     */
    private inner class ImageSync(private val socket: WebSocket, private val sessionScope: CoroutineScope) {
        private var profileHashes: Set<String> = emptySet()
        private var stripHashes: Set<String> = emptySet()
        private var wanted: Set<String> = emptySet()
        private val requested = HashSet<String>()

        fun onProfile(profile: RemoteProfile) {
            profileHashes = profile.pages.flatMap { page -> page.keys.mapNotNull { it.imageHash } }.toSet()
            sync()
        }

        fun onStrip(strip: TouchStrip) {
            stripHashes = strip.imageHashes
            sync()
        }

        private fun sync() {
            wanted = profileHashes + stripHashes
            mutableKeyImages.update { current -> current.filterKeys(wanted::contains) }
            for (hash in wanted - mutableKeyImages.value.keys - requested) {
                requested += hash
                sessionScope.launch {
                    // Re-verify cached bytes too: a corrupted cache file must not reach the screen.
                    val cached = withContext(ioDispatcher) { imageCache.get(hash)?.takeIf { sha256Hex(it) == hash } }
                    if (cached != null) publish(hash, cached)
                    else socket.send(RemoteProtocol.encode(ClientMessage.GetImage(hash)))
                }
            }
        }

        fun onImage(message: ServerMessage.Image) {
            if (message.hash !in wanted) return
            val bytes = message.verifiedImageBytes() ?: return
            publish(message.hash, bytes)
            sessionScope.launch(ioDispatcher) { imageCache.put(message.hash, bytes) }
        }

        private fun publish(hash: String, bytes: ByteArray) {
            if (hash in wanted) mutableKeyImages.update { it + (hash to bytes) }
        }
    }

    private fun outcomeOf(errorCode: String?): SocketOutcome =
        if (errorCode != null) SocketOutcome.Rejected(errorCode) else SocketOutcome.Dropped

    private fun reject(endpoint: DesktopEndpoint, errorCode: String) {
        mutableState.value = when (errorCode) {
            "PAIRING_REQUIRED" -> {
                store.forget(endpoint)
                ConnectionState.NeedsPairing(endpoint, PairingProblem.PairingRevoked)
            }
            "BAD_CODE" -> ConnectionState.NeedsPairing(endpoint, PairingProblem.WrongCode)
            "TOO_MANY_ATTEMPTS" -> ConnectionState.NeedsPairing(endpoint, PairingProblem.TooManyAttempts)
            "UNSUPPORTED_VERSION" -> ConnectionState.Failed(endpoint, ConnectionFailure.UnsupportedVersion)
            else -> ConnectionState.Failed(endpoint, ConnectionFailure.ProtocolError)
        }
    }

    private sealed interface SocketOutcome {
        data object Dropped : SocketOutcome
        data class Rejected(val errorCode: String) : SocketOutcome
    }

    private sealed interface SocketEvent {
        data object Open : SocketEvent
        data class Text(val text: String) : SocketEvent
        data class Closed(val code: Int) : SocketEvent
        data object Failed : SocketEvent
    }

    private class ChannelListener(private val events: Channel<SocketEvent>) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            events.trySend(SocketEvent.Open)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            events.trySend(SocketEvent.Text(text))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null) // acknowledge so OkHttp reaches onClosed promptly
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            events.trySend(SocketEvent.Closed(code))
            events.close()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            events.trySend(SocketEvent.Failed)
            events.close()
        }
    }

    companion object {
        val DEFAULT_RECONNECT_DELAYS_MS = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
        private const val PRESS_BUFFER = 32
        private const val NORMAL_CLOSURE = 1000
        /** 20 slides per second per slider (PROTOCOL.md v1.2). */
        private const val SLIDE_INTERVAL_MS = 50L
        private const val NANOS_PER_MS = 1_000_000L

        /**
         * Errors after which the server closes the socket and retrying won't help. `BAD_MESSAGE`
         * also ends the session, but only before authentication (afterwards the server keeps us).
         */
        private val SESSION_ENDING_ERRORS = setOf(
            "PAIRING_REQUIRED", "BAD_CODE", "TOO_MANY_ATTEMPTS", "UNSUPPORTED_VERSION", "NOT_AUTHENTICATED",
        )
    }
}
