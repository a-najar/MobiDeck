package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ClientFeatures
import dev.youdroid.mobideck.domain.remote.ConnectionFailure
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.InputPacer
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.KeyModifier
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.Motion
import dev.youdroid.mobideck.domain.remote.MotionCoalescer
import dev.youdroid.mobideck.domain.remote.MotionKind
import dev.youdroid.mobideck.domain.remote.PointerButton
import dev.youdroid.mobideck.domain.remote.RemoteInputRules
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.domain.remote.ShowPageHint
import dev.youdroid.mobideck.domain.remote.applying
import dev.youdroid.mobideck.domain.remote.PairingProblem
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.RelayFrame
import dev.youdroid.mobideck.domain.remote.RelayLink
import dev.youdroid.mobideck.domain.remote.RelayListener
import dev.youdroid.mobideck.data.remote.relay.isMdx1
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.data.remote.relay.SocketRelayFrame
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.TouchStrip
import dev.youdroid.mobideck.domain.remote.WebcamRules
import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.protocol.ServerMessage
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicLong
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * [DeckRemote] over a WebSocket (protocol v1). The transport is the [sockets] port: Ktor
 * (`KtorDeckSocketFactory` in ktorMain, any engine) or OkHttp on Android (`OkHttpDeckSocketFactory`).
 *
 * Threading: [scope] must be single-threaded (the app uses `Dispatchers.Main.immediate`).
 * Transport callbacks only push into a channel; all state changes happen in the session
 * coroutine, so cancelling a session from [connect]/[disconnect] can never race with it.
 * v1.6 relay traffic (JSON and MDX1 binary) takes the same path, so its order is kept and the
 * [RelayListener] runs on [scope]'s thread.
 */
class WebSocketDeckRemote(
    private val sockets: DeckSocketFactory,
    private val store: PairingStore,
    private val deviceName: String,
    private val scope: CoroutineScope,
    private val imageCache: KeyImageCache,
    /** Key-image cache I/O. Android passes `Dispatchers.IO`; common code has only [Dispatchers.Default]. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
    /**
     * What this app build can do, sent on hello/pair. A platform without the webcam pipeline or the
     * relay background work leaves `camera` / `relay` out, so desktops never start those flows with it.
     */
    private val clientFeatures: List<String> = ClientFeatures.ALL,
) : DeckRemote {

    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val mutablePressResults = MutableSharedFlow<PressResult>(extraBufferCapacity = PRESS_BUFFER)
    override val pressResults: Flow<PressResult> = mutablePressResults.asSharedFlow()

    private val mutableStrip = MutableStateFlow<TouchStrip?>(null)
    override val strip: StateFlow<TouchStrip?> = mutableStrip.asStateFlow()

    private val mutableKeyImages = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    override val keyImages: StateFlow<Map<String, ByteArray>> = mutableKeyImages.asStateFlow()

    // ---- v1.4 ----
    private val mutableServerFeatures = MutableStateFlow<Set<String>>(emptySet())
    override val serverFeatures: StateFlow<Set<String>> = mutableServerFeatures.asStateFlow()

    private val mutableKeyStates = MutableStateFlow<Map<String, KeyStateOverride>>(emptyMap())
    override val keyStates: StateFlow<Map<String, KeyStateOverride>> = mutableKeyStates.asStateFlow()

    private val mutableShowPageHints = MutableSharedFlow<ShowPageHint>(extraBufferCapacity = HINT_BUFFER)
    override val showPageHints: Flow<ShowPageHint> = mutableShowPageHints.asSharedFlow()

    private val mutableProfiles = MutableStateFlow<DeckProfiles?>(null)
    override val profiles: StateFlow<DeckProfiles?> = mutableProfiles.asStateFlow()

    // ---- v1.5 camera ----
    private val mutableCameraDemand = MutableStateFlow(CameraDemand.NONE)
    override val cameraDemand: StateFlow<CameraDemand> = mutableCameraDemand.asStateFlow()

    /** True once `cameraStatus streaming:true` went out on the current socket; frames need it. */
    @Volatile private var cameraStreaming = false

    override fun setCameraStreaming(streaming: Boolean, facing: CameraFacing) {
        if (mutableState.value !is ConnectionState.Connected || ServerFeatures.CAMERA !in mutableServerFeatures.value) {
            cameraStreaming = false
            return
        }
        // Frames stop before the "stopped" status goes out, and start only after "started" did.
        if (!streaming) cameraStreaming = false
        val sent = activeSocket?.send(RemoteProtocol.encode(ClientMessage.CameraStatus(streaming, facing.wire))) ?: false
        if (streaming) cameraStreaming = sent
    }

    override fun sendCameraFrame(jpeg: ByteArray): Boolean {
        if (!cameraStreaming || !mutableCameraDemand.value.want) return false
        if (mutableState.value !is ConnectionState.Connected || ServerFeatures.CAMERA !in mutableServerFeatures.value) return false
        if (!WebcamRules.isSendable(jpeg)) return false
        val socket = activeSocket ?: return false
        // Drop rather than queue: a frame that waits behind two others is already stale.
        if (!WebcamRules.canQueue(socket.queueSize(), jpeg.size)) return false
        return socket.send(jpeg.toByteString())
    }

    // ---- v1.6 relay ----
    @Volatile private var relayListener: RelayListener? = null

    /** PROTOCOL.md v1.6: both ends must list `relay`, so a platform without relay support never sends it. */
    private val relaySupportedHere: Boolean = ClientFeatures.RELAY in clientFeatures

    /** Relay traffic flows only while connected, and only when this phone and the desktop both list `relay`. */
    private val canRelay: Boolean
        get() = relaySupportedHere &&
            mutableState.value is ConnectionState.Connected &&
            ServerFeatures.RELAY in mutableServerFeatures.value

    override val relay: RelayLink = object : RelayLink {
        override fun setRelayListener(listener: RelayListener?) {
            relayListener = listener
        }

        override fun sendRelayText(json: String): Boolean = canRelay && activeSocket?.send(json) == true

        override fun sendRelayFrame(frame: RelayFrame): Boolean {
            if (!canRelay) return false
            // A frame received on another connection goes out as the very same bytes.
            val bytes = (frame as? SocketRelayFrame)?.bytes ?: ByteArray(frame.size) { frame[it] }.toByteString()
            return activeSocket?.send(bytes) == true
        }

        override val queuedBytes: Long get() = activeSocket?.queueSize() ?: 0L
    }

    private fun onRelayText(text: String) {
        if (canRelay && RelayWire.isRelayMessage(text)) relayListener?.onRelayText(text)
    }

    /** Server → phone binary is only ever relay data: MDX1 from a `relay` desktop. Anything else is dropped. */
    private fun onBinary(bytes: ByteString) {
        if (!canRelay) return
        val frame = SocketRelayFrame(bytes)
        if (frame.isMdx1()) relayListener?.onRelayFrame(frame)
    }

    private var session: Job? = null
    @Volatile private var activeSocket: DeckSocket? = null
    private val requestCounter = AtomicLong(0L)

    override fun connect(endpoint: DesktopEndpoint) = startSession(endpoint, pairingCode = null)

    override fun pair(code: String) {
        val endpoint = (mutableState.value as? ConnectionState.NeedsPairing)?.endpoint ?: return
        startSession(endpoint, code)
    }

    override fun press(keyId: String, gesture: KeyGesture) {
        if (mutableState.value !is ConnectionState.Connected) return
        // PROTOCOL.md v1.4: a non-tap gesture only when the desktop advertises it.
        if (gesture != KeyGesture.Tap && ServerFeatures.GESTURES !in mutableServerFeatures.value) {
            mutablePressResults.tryEmit(PressResult(keyId, ok = false, message = null))
            return
        }
        val message = ClientMessage.Press(
            keyId = keyId,
            requestId = "r-${requestCounter.addAndFetch(1L)}",
            gesture = gesture.takeIf { it != KeyGesture.Tap }?.wire,
        )
        val sent = activeSocket?.send(RemoteProtocol.encode(message)) ?: false
        if (!sent) mutablePressResults.tryEmit(PressResult(keyId, ok = false, message = null))
    }

    override fun selectProfile(profileId: String) {
        sendIfAdvertised(ServerFeatures.PROFILES, ClientMessage.SelectProfile(profileId))
    }

    override fun movePointer(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        offerMotion(MotionKind.Pointer, dx, dy)
    }

    override fun scroll(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        offerMotion(MotionKind.Scroll, dx, dy)
    }

    override fun click(button: PointerButton, state: ClickState) {
        flushMotion() // the click must land where the pointer was moved to, not before it
        sendPaced(ServerFeatures.POINTER, ClientMessage.Click(button.wire, state.wire))
    }

    // PROTOCOL.md v1.4: ≤ 60 pointer/scroll messages per second, deltas summed (never dropped).
    // Callers may be on any thread, so the coalescer is guarded; the deferred flush runs on [scope].
    private val motion = MotionCoalescer()
    private val motionLock = SynchronizedObject()
    private var motionFlush: Job? = null

    private fun offerMotion(kind: MotionKind, dx: Float, dy: Float) {
        if (mutableState.value !is ConnectionState.Connected || ServerFeatures.POINTER !in mutableServerFeatures.value) return
        val due = synchronized(motionLock) {
            val now = nowMs()
            motion.offer(kind, dx, dy, now).also { sent ->
                if (sent.isEmpty() && motionFlush?.isActive != true) {
                    val wait = motion.msUntilDue(now)
                    motionFlush = scope.launch {
                        delay(wait)
                        flushMotion()
                    }
                }
            }
        }
        due.forEach(::sendMotion)
    }

    private fun flushMotion() {
        synchronized(motionLock) { motion.drain(nowMs()) }.forEach(::sendMotion)
    }

    private fun clearMotion() {
        synchronized(motionLock) {
            motion.clear()
            motionFlush?.cancel()
            motionFlush = null
        }
    }

    private fun sendMotion(m: Motion) {
        val message = when (m.kind) {
            MotionKind.Pointer -> ClientMessage.Pointer(m.dx.clampDelta(), m.dy.clampDelta())
            MotionKind.Scroll -> ClientMessage.Scroll(m.dx.clampDelta(), m.dy.clampDelta())
        }
        sendIfAdvertised(ServerFeatures.POINTER, message)
    }

    override fun typeText(text: String) {
        if (!RemoteInputRules.isTypeable(text)) return
        sendPaced(ServerFeatures.KEYBOARD, ClientMessage.TypeText(text))
    }

    override fun typeKey(key: String, modifiers: Set<KeyModifier>) {
        if (key !in RemoteInputRules.TYPE_KEY_NAMES) return
        sendPaced(ServerFeatures.KEYBOARD, ClientMessage.TypeKey(key, modifiers.sortedBy { it.ordinal }.map { it.wire }))
    }

    // PROTOCOL.md v1.4: click + typeText + typeKey ≤ 30/s, and the desktop DROPS the excess. One
    // keyboard edit can be 30+ messages (Backspaces then text), so they are paced, never dropped.
    // Sends happen under the lock so the order on the wire is the order of the calls.
    private val inputPacer = InputPacer<PacedInput>(merge = ::mergeTyping)
    private val inputLock = SynchronizedObject()
    private var inputFlush: Job? = null

    private data class PacedInput(val feature: String, val message: ClientMessage)

    /** Two waiting `typeText`s become one while it stays within the 256-unit limit. */
    private fun mergeTyping(queued: PacedInput, next: PacedInput): PacedInput? {
        val a = queued.message as? ClientMessage.TypeText ?: return null
        val b = next.message as? ClientMessage.TypeText ?: return null
        val text = a.text + b.text
        return if (text.length <= RemoteInputRules.MAX_TYPE_TEXT) queued.copy(message = ClientMessage.TypeText(text)) else null
    }

    private fun sendPaced(feature: String, message: ClientMessage) {
        if (mutableState.value !is ConnectionState.Connected || feature !in mutableServerFeatures.value) return
        synchronized(inputLock) {
            inputPacer.offer(PacedInput(feature, message), nowMs()).forEach { sendIfAdvertised(it.feature, it.message) }
            scheduleInputFlush()
        }
    }

    /** Must hold [inputLock]. */
    private fun scheduleInputFlush() {
        val wait = inputPacer.msUntilNext(nowMs()) ?: return
        if (inputFlush?.isActive == true) return
        inputFlush = scope.launch {
            delay(wait)
            synchronized(inputLock) {
                inputFlush = null
                inputPacer.release(nowMs()).forEach { sendIfAdvertised(it.feature, it.message) }
                scheduleInputFlush()
            }
        }
    }

    private fun clearPacedInput() {
        synchronized(inputLock) {
            inputPacer.clear()
            inputFlush?.cancel()
            inputFlush = null
        }
    }

    /** v1.4 client → server messages go out only while connected and while their feature is advertised. */
    private fun sendIfAdvertised(feature: String, message: ClientMessage) {
        if (mutableState.value !is ConnectionState.Connected || feature !in mutableServerFeatures.value) return
        activeSocket?.send(RemoteProtocol.encode(message))
    }

    private fun Float.clampDelta(): Float = coerceIn(-RemoteInputRules.MAX_DELTA, RemoteInputRules.MAX_DELTA)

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

    private val clockOrigin = TimeSource.Monotonic.markNow()

    private fun nowMs(): Long = clockOrigin.elapsedNow().inWholeMilliseconds

    override fun disconnect() {
        session?.cancel()
        session = null
        mutableStrip.value = null
        mutableKeyImages.value = emptyMap()
        clearV14State()
        mutableState.value = ConnectionState.Idle
    }

    private fun clearV14State() {
        clearMotion()
        clearPacedInput()
        mutableServerFeatures.value = emptySet()
        mutableKeyStates.value = emptyMap()
        mutableProfiles.value = null
        clearCamera()
    }

    /** A new socket (or none) knows nothing about our stream; the desktop re-sends its demand. */
    private fun clearCamera() {
        cameraStreaming = false
        mutableCameraDemand.value = CameraDemand.NONE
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
        code != null -> ClientMessage.Pair(RemoteProtocol.VERSION, store.deviceId, deviceName, code, clientFeatures)
        else -> store.tokenFor(endpoint)?.let { token ->
            ClientMessage.Hello(RemoteProtocol.VERSION, store.deviceId, deviceName, token, clientFeatures)
        }
    }

    private suspend fun runSocket(
        endpoint: DesktopEndpoint,
        auth: ClientMessage,
        onConnected: (ConnectionState.Connected) -> Unit,
    ): SocketOutcome {
        val socket = sockets.open(endpoint.webSocketUrl())
        val events = socket.events
        var resolved = endpoint
        var serverName = endpoint.name
        var rejection: String? = null
        var authenticated = false
        val images = ImageSync(socket, CoroutineScope(currentCoroutineContext()))
        try {
            for (event in events) {
                when (event) {
                    DeckSocketEvent.Open -> {
                        activeSocket = socket
                        clearV14State() // a reconnect may reach an older or reconfigured desktop
                        socket.send(RemoteProtocol.encode(auth))
                    }
                    is DeckSocketEvent.Text -> when (val message = RemoteProtocol.decode(event.text)) {
                        is ServerMessage.Welcome -> {
                            authenticated = true
                            mutableServerFeatures.value = message.features.featureNames()
                            serverName = message.serverName
                            resolved = endpoint.copy(serverId = message.serverId)
                            val token = message.token
                            // v1.6: remembered under the desktop's own name, for the rail tab after a relaunch.
                            val named = endpoint.copy(name = message.serverName)
                            if (token != null) store.saveToken(named, message.serverId, token)
                            else store.rememberServer(named, message.serverId)
                        }
                        is ServerMessage.Layout -> {
                            val connected = ConnectionState.Connected(resolved, serverName, message.profile.toDomain())
                            mutableKeyStates.value = emptyMap() // overrides belong to the previous layout
                            mutableState.value = connected
                            onConnected(connected)
                            images.onProfile(connected.profile)
                            images.onKeyStates(emptyMap())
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
                        is ServerMessage.Features -> {
                            val features = message.features.featureNames()
                            mutableServerFeatures.value = features
                            if (ServerFeatures.CAMERA !in features) clearCamera()
                        }
                        is ServerMessage.CameraDemandDto -> mutableCameraDemand.value = message.toDomain()
                        is ServerMessage.KeyState -> {
                            val next = mutableKeyStates.value.applying(message.toDomain())
                            mutableKeyStates.value = next
                            images.onKeyStates(next)
                        }
                        is ServerMessage.ShowPage -> message.toDomain()?.let(mutableShowPageHints::tryEmit)
                        is ServerMessage.Profiles -> mutableProfiles.value = message.toDomain()
                        null -> if (authenticated) onRelayText(event.text) // v1.6 relay, or unknown from a newer companion
                    }
                    is DeckSocketEvent.Binary -> if (authenticated) onBinary(event.bytes)
                    is DeckSocketEvent.Closed ->
                        return outcomeOf(rejection ?: RemoteProtocol.errorCodeForClose(event.code))
                    DeckSocketEvent.Failed -> return outcomeOf(rejection)
                }
            }
            return SocketOutcome.Dropped
        } finally {
            if (activeSocket === socket) activeSocket = null
            clearCamera() // nothing may stream to a socket that is gone
            socket.close(NORMAL_CLOSURE, null)
        }
    }

    /**
     * Keeps [keyImages] in step with the current profile for one socket: disk cache first,
     * then `getImage` for anything missing (once per hash while a layout wants it). Only pictures whose
     * bytes match the hash the layout announced are ever published.
     */
    private inner class ImageSync(private val socket: DeckSocket, private val sessionScope: CoroutineScope) {
        private var profileHashes: Set<String> = emptySet()
        private var stripHashes: Set<String> = emptySet()
        private var keyStateHashes: Set<String> = emptySet()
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

        /** v1.4: now-playing artwork and other override pictures are fetched like key images. */
        fun onKeyStates(states: Map<String, KeyStateOverride>) {
            keyStateHashes = states.values.mapNotNullTo(HashSet()) { it.imageHash }
            sync()
        }

        private fun sync() {
            wanted = profileHashes + stripHashes + keyStateHashes
            mutableKeyImages.update { current -> current.filterKeys(wanted::contains) }
            // A picture dropped here (deck switch, page edit) must be fetched again if a later layout uses it.
            requested.retainAll(wanted)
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

    companion object {
        val DEFAULT_RECONNECT_DELAYS_MS = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
        private const val PRESS_BUFFER = 32
        private const val HINT_BUFFER = 4
        private const val NORMAL_CLOSURE = 1000
        /** 20 slides per second per slider (PROTOCOL.md v1.2). */
        private const val SLIDE_INTERVAL_MS = 50L

        /**
         * Errors after which the server closes the socket and retrying won't help. `BAD_MESSAGE`
         * also ends the session, but only before authentication (afterwards the server keeps us).
         */
        private val SESSION_ENDING_ERRORS = setOf(
            "PAIRING_REQUIRED", "BAD_CODE", "TOO_MANY_ATTEMPTS", "UNSUPPORTED_VERSION", "NOT_AUTHENTICATED",
        )
    }
}

/**
 * `ws://host:port/`. A bare IPv6 literal (as NSD may report it) gets brackets, as URLs require.
 */
internal fun DesktopEndpoint.webSocketUrl(): String {
    val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
    return "ws://$literal:$port/"
}
