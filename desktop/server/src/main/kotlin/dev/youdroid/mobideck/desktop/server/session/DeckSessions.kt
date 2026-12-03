package dev.youdroid.mobideck.desktop.server.session

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.camera.CameraDemand
import dev.youdroid.mobideck.desktop.server.camera.CameraFacing
import dev.youdroid.mobideck.desktop.server.camera.CameraLimits
import dev.youdroid.mobideck.desktop.server.camera.CameraService
import dev.youdroid.mobideck.desktop.server.camera.CameraSource
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateHub
import dev.youdroid.mobideck.desktop.server.live.LiveKeyService
import dev.youdroid.mobideck.desktop.server.live.NoLiveKeys
import dev.youdroid.mobideck.desktop.server.deck.snippetTemplates
import dev.youdroid.mobideck.desktop.server.deck.Gestures
import dev.youdroid.mobideck.desktop.server.deck.KeyRoute
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.RunOutcome
import dev.youdroid.mobideck.desktop.server.deck.routeKeyPress
import dev.youdroid.mobideck.desktop.server.deck.toWireProfile
import dev.youdroid.mobideck.desktop.server.follow.FollowAppService
import dev.youdroid.mobideck.desktop.server.input.ClickState
import dev.youdroid.mobideck.desktop.server.input.InputInjector
import dev.youdroid.mobideck.desktop.server.input.InputOutcome
import dev.youdroid.mobideck.desktop.server.input.Modifier
import dev.youdroid.mobideck.desktop.server.input.PointerButton
import dev.youdroid.mobideck.desktop.server.pairing.PairOutcome
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.relay.NoRelaySessions
import dev.youdroid.mobideck.desktop.server.relay.PhoneRelayLink
import dev.youdroid.mobideck.desktop.server.relay.RelayOutcome
import dev.youdroid.mobideck.desktop.server.relay.RelaySessions
import dev.youdroid.mobideck.desktop.server.relay.relayActionFor
import dev.youdroid.mobideck.protocol.relay.Mdx1
import dev.youdroid.mobideck.protocol.relay.RelayCodec
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import dev.youdroid.mobideck.protocol.relay.RelayParse
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.desktop.server.strip.StripService
import dev.youdroid.mobideck.desktop.server.strip.StripTarget
import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.CloseCodes
import dev.youdroid.mobideck.protocol.ErrorCodes
import dev.youdroid.mobideck.protocol.ProfileDto
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.protocol.ServerFeatureNames
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.ServerMessages
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import java.util.Base64
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The session layer: every WebSocket connection from accept to close. Port of `startServer` in
 * desktop-companion/src/server.ts (phase-1 scope: handshake, pairing, layout, presses, images,
 * remote input; strip, live keys, profiles, camera and relay arrive with their phases — until then
 * their messages are answered as the reference answers them without those services).
 *
 * Rules kept from the reference:
 * - `hello` / `pair` within [handshakeTimeoutMs] or NOT_AUTHENTICATED + close 4001; any authenticated
 *   type (or a binary frame) before that → 4001; UNSUPPORTED_VERSION → 4002; bad token → 4003;
 *   wrong code → 4004; fifth wrong code → 4005 and a new code.
 * - After authentication errors never close the socket, except a revoke: pairing is re-checked on
 *   every press / slide / image / input message, and [disconnectDevice] closes with 4003.
 * - Sliding-window limits per connection (presses, images, slides, motion, input).
 * - Several connections of one device are allowed, as in the reference (a reconnect may overlap
 *   the old socket's close).
 */
class DeckSessions(
    private val identity: ServerIdentity,
    private val pairing: PairingService,
    config: ProfileConfig,
    private val execution: ActionExecution,
    private val platform: Platform,
    private val clock: Clock = SystemClock,
    private val logger: ServerLogger = ServerLogger.SILENT,
    private val events: SessionEvents = SessionEvents.NONE,
    images: ProfileImages = ProfileImages.NONE,
    /** v1.4 remote input; used only while `pointer` / `keyboard` are advertised. */
    private val remoteInput: InputInjector? = null,
    features: List<String> = DEFAULT_FEATURES,
    private val handshakeTimeoutMs: Long = ProtocolLimits.HANDSHAKE_TIMEOUT_MS,
    /** v1.4 decks: advertises `profiles`, sends the deck list and answers `selectProfile`. Null = one deck. */
    private val profiles: SessionProfiles? = null,
    // Phase 3: each agent adds its parameters (always with a default) only under its own marker,
    // so parallel branches merge cleanly. See docs/desktop-compose-plan.md "Phase 3 — division of work".
    // -- KEYSTATE-LIVE --
    /** v1.4 key overrides (live keys, toggles): a `keyState` snapshot after each layout, live broadcasts. */
    private val keyStates: KeyStateHub? = null,
    /** v1.4 live / toggle keys: told every profile, held while a phone is connected, flips toggles. */
    private val liveKeys: LiveKeyService = NoLiveKeys,

    // -- STRIP-FOLLOW --
    /** v1.2 Touch strip: `strip` after the layout, `strip:` / `fn:` presses, `slide`, app icons. Null = no strip. */
    private val strip: StripService? = null,
    /** v1.4 follow-the-frontmost-app: gets every deck (its `showPage` hints are sent with [sendToPhones]). */
    private val follow: FollowAppService? = null,

    // -- REMOTE-INPUT --

    // -- SECURITY --

    // Phase 4 (docs/desktop-compose-plan.md "Phase 4 — division of work"): same rule, own marker only.
    // -- RELAY-ENDPOINT --
    /** v1.6 relay endpoint: sessions with `relay` on both sides become its links; `sendClipboard` / `sendFiles` presses. */
    private val relay: RelaySessions = NoRelaySessions,

    // -- CLIPBOARD --
    /** v1.4 clipboard history: told every profile (pasteClip previews), held while a phone is connected. */
    private val clipboardHistory: dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryService? = null,

    // Phase 5 (docs/desktop-compose-plan.md "Phase 5 — division of work"): same rule, own marker only.
    // -- CAMERA-CORE --
    /** v1.5 webcam (macOS): `cameraStatus`, binary JPEG frames and `cameraDemand` while `camera` is advertised. Null = no camera. */
    private val camera: CameraService? = null,
    /** CAMERA-CORE: where the camera demand is followed (each change becomes `cameraDemand` to `camera` phones). */
    cameraScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),

) : SessionHandler {

    private class Deck(val config: ProfileConfig, val images: ProfileImages, val wire: ProfileDto, val wireJson: String)

    @Volatile private var deck: Deck = deckOf(config, images)

    @Volatile private var advertised: List<String> = withProfiles(features)

    init {
        // STRIP-FOLLOW: the strip and follow-the-app start from this deck.
        strip?.setProfile(config, images)
        follow?.setProfile(config)
    }

    private val sessions = CopyOnWriteArraySet<Session>()

    /** RELAY-ENDPOINT: binary frames up to a full MDX1 chunk when the relay is on; text frames stay at 64 KiB (checked on arrival). */
    override val maxFrameBytes: Long = maxOf(
        SessionHandler.TEXT_FRAME_BYTES,
        if (relay.available) RelayWire.MAX_RELAY_FRAME_BYTES.toLong() else 0L,
        if (camera != null) CameraLimits.MAX_BINARY_FRAME_BYTES.toLong() else 0L, // CAMERA-CORE: protocol.ts maxPayloadFor
    )

    // KEYSTATE-LIVE: live broadcasts reach only phones that render keyState, filtered to the layout's keys.
    private val keyStateSubscription: AutoCloseable? = keyStates?.subscribe(::broadcastKeyState)

    init {
        liveKeys.setProfile(config)
        clipboardHistory?.setProfile(config) // CLIPBOARD
    }

    /**
     * Key actions run like the reference's event loop: one thread at a time, overlapping only while an
     * action suspends (a slow action never blocks the next press; runners never see two threads at once).
     */
    private val actionDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val mutableConnected = MutableStateFlow<List<ConnectedDevice>>(emptyList())

    /** Snapshot and publish of [connectedDevices] happen together, so an older list never wins. */
    private val connectionsLock = Any()

    /** Authenticated connections (one entry per connection), for the window's "connected" dots. */
    val connectedDevices: StateFlow<List<ConnectedDevice>> = mutableConnected.asStateFlow()

    val config: ProfileConfig get() = deck.config

    fun features(): List<String> = advertised

    /** Swaps the profile (and its images) and pushes the layout if what phones see changed. */
    fun updateDeck(config: ProfileConfig, images: ProfileImages = ProfileImages.NONE) {
        val previous = deck
        val next = deckOf(config, images)
        deck = next
        if (next.wireJson != previous.wireJson) broadcast(::sendLayout)
        liveKeys.setProfile(config) // KEYSTATE-LIVE: after the layout, as the reference's updateConfig
        // After the layout: the strip re-sends itself only if what phones see changed.
        strip?.setProfile(config, images)
        follow?.setProfile(config)
        clipboardHistory?.setProfile(config) // CLIPBOARD: as the reference's updateConfig
    }

    /** Sends [message] to every authenticated phone (strip changes, slider values, `showPage` hints). */
    fun sendToPhones(message: ServerMessage) {
        broadcast { send(it, message) }
    }

    /** v1.4: replaces the advertised features and tells every phone (no-op if unchanged). */
    fun setFeatures(features: List<String>) {
        val unique = withProfiles(features)
        if (unique.toSet() == advertised.toSet() && unique.size == advertised.size) return
        advertised = unique
        broadcast { send(it, ServerMessages.features(unique)) }
        // RELAY-ENDPOINT: relay routes follow the feature (server.ts setFeatures).
        authenticatedSessions().forEach { if (relayEnabled()) attachRelay(it) else detachRelay(it) }
        cameraFeaturesChanged() // CAMERA-CORE
    }

    /** v1.4: the deck list or the active deck changed; every phone gets a fresh `profiles` message. */
    fun profilesChanged() {
        broadcast(::sendProfiles)
    }

    /** `profiles` is advertised exactly when there is a deck switcher (server.ts `defaultFeatures`). */
    private fun withProfiles(features: List<String>): List<String> {
        val unique = features.distinct()
        if (profiles == null || ServerFeatureNames.PROFILES in unique) return unique
        // Same order as the reference: gestures, profiles, then the rest.
        val at = unique.indexOf(ServerFeatureNames.GESTURES) + 1
        return unique.take(at) + ServerFeatureNames.PROFILES + unique.drop(at)
    }

    /** Closes the device's connections with PAIRING_REQUIRED (used right after revoking it). */
    fun disconnectDevice(deviceId: String) {
        sessions.filter { it.device?.deviceId == deviceId && !it.closing }.forEach {
            fail(it, ErrorCodes.PAIRING_REQUIRED, UNPAIRED, CloseCodes.PAIRING_REQUIRED)
            stopCameraStreamOf(it) // CAMERA-CORE: a revoked streamer stops at once
        }
    }

    /** Server shutdown: closes every connection with 1001. */
    fun closeAll() {
        cameraDemandWatcher?.cancel() // CAMERA-CORE: server.ts close unsubscribes the camera
        sessions.forEach { session ->
            val wasCounted = synchronized(session) {
                val counted = session.device != null && !session.closing
                session.closing = true
                session.enqueueClose(CloseReason.Codes.GOING_AWAY.code, "Server shutting down")
                counted
            }
            if (wasCounted) notifyConnections()
        }
    }

    // ---------------------------------------------------------------------------------------------

    private class AuthenticatedDevice(val deviceId: String, val deviceName: String, val tokenHash: String)

    private sealed interface Outgoing {
        class Text(val text: String) : Outgoing

        class Close(val code: Short, val reason: String) : Outgoing

        /** RELAY-ENDPOINT: one MDX1 chunk. */
        class Binary(val bytes: ByteArray) : Outgoing
    }

    private inner class Session(val socket: DefaultWebSocketServerSession) {
        val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
        @Volatile var device: AuthenticatedDevice? = null
        @Volatile var closing = false
        @Volatile var clientFeatures: Set<String> = emptySet()
        @Volatile var usedRemoteInput = false
        /**
         * Set (under the session's lock) once `welcome` and the initial state are queued. Until then
         * broadcasts wait in [heldBroadcasts], so nothing reaches a phone before its `welcome`.
         */
        var ready = false
        val heldBroadcasts = mutableListOf<() -> Unit>()
        /** KEYSTATE-LIVE: set with the first keyState snapshot; live broadcasts only after it (never before welcome). */
        @Volatile var keyStateReady = false
        @Volatile var lastRateLimitedErrorAt = Long.MIN_VALUE
        /** RELAY-ENDPOINT: set while both sides have `relay` (this session is a route to other computers). */
        @Volatile var relayLink: PhoneRelayLink? = null
        val pressLimiter = SlidingWindowLimiter(ProtocolLimits.MAX_PRESSES_PER_SECOND, clock)
        val imageLimiter = SlidingWindowLimiter(ProtocolLimits.MAX_IMAGE_REQUESTS_PER_SECOND, clock)
        val slideLimiter = SlidingWindowLimiter(ProtocolLimits.MAX_SLIDES_PER_SECOND, clock)
        val motionLimiter = SlidingWindowLimiter(ProtocolLimits.MAX_MOTION_PER_SECOND, clock)
        val inputLimiter = SlidingWindowLimiter(ProtocolLimits.MAX_INPUT_PER_SECOND, clock)

        // CAMERA-CORE (server.ts Session "v1.5 camera")
        val cameraFrameLimiter = SlidingWindowLimiter(CameraLimits.MAX_CAMERA_FPS, clock)
        val cameraStatusLimiter = SlidingWindowLimiter(CameraLimits.MAX_CAMERA_STATUS_PER_SECOND, clock)
        @Volatile var lastCameraErrorAt: Long? = null
        /** The last `cameraDemand` sent (guarded by `cameraLock`), so unchanged demands aren't re-sent. */
        var lastCameraDemand: CameraDemand? = null

        /**
         * Accepted remote-input messages, injected one at a time in arrival order. Bounded like the
         * reference helper's pending queue: past it the phone hears "busy" instead of input piling up.
         */
        val input = Channel<ClientMessage>(MAX_PENDING_INPUT)

        /** Queues the close frame; nothing can be sent after it. */
        fun enqueueClose(code: Short, reason: String) {
            outgoing.trySend(Outgoing.Close(code, reason))
            outgoing.close()
        }
    }

    override suspend fun handle(socket: DefaultWebSocketServerSession) = coroutineScope {
        val session = Session(socket)
        sessions += session
        val writer = launch { writeLoop(session) }
        val injector = launch { for (message in session.input) inject(session, message) }
        val handshakeTimer = launch {
            delay(handshakeTimeoutMs)
            if (session.device == null && !session.closing) fail(session, ErrorCodes.NOT_AUTHENTICATED, "Handshake timed out", CloseCodes.NOT_AUTHENTICATED)
        }
        try {
            for (frame in socket.incoming) {
                if (session.closing) continue
                when (frame) {
                    is Frame.Text -> if (frame.data.size > SessionHandler.TEXT_FRAME_BYTES) closeTooLarge(session) else onText(session, frame.readText(), this)
                    is Frame.Binary -> onBinary(session, frame.data)
                    else -> Unit
                }
            }
        } finally {
            // Runs even when Ktor cancels this handler (server stop): skipping it would leak a held
            // mouse button and leave a stale "connected" entry.
            withContext(NonCancellable) {
                handshakeTimer.cancel()
                val wasCounted = synchronized(session) { session.device != null && !session.closing }
                sessions -= session
                detachRelay(session) // RELAY-ENDPOINT: its transfers pause and wait for a resume
                stopCameraStreamOf(session) // CAMERA-CORE: the other phones may stream again
                // Input still queued for a phone that went away is dropped, not injected.
                session.input.close()
                injector.cancelAndJoin()
                session.outgoing.close()
                // v1.4: never leave a mouse button held down by a phone that went away.
                if (session.usedRemoteInput) remoteInput?.releaseAll()
                if (wasCounted) notifyConnections()
                writer.join()
            }
        }
    }

    private suspend fun writeLoop(session: Session) {
        try {
            for (message in session.outgoing) {
                when (message) {
                    is Outgoing.Text -> session.socket.send(Frame.Text(message.text))
                    is Outgoing.Binary -> session.socket.send(Frame.Binary(true, message.bytes))
                    is Outgoing.Close -> {
                        session.socket.close(CloseReason(message.code, message.reason))
                        return
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The peer went away mid-send; the read loop ends on its own.
        }
    }

    /** v1.6 dispatch (server.ts onMessage): "MDX1" → transfers, FF D8 → camera (v1.5), anything else dropped. */
    private fun onBinary(session: Session, frame: ByteArray) {
        if (session.device == null) return fail(session, ErrorCodes.BAD_MESSAGE, "Binary frames are not supported", CloseCodes.NOT_AUTHENTICATED)
        if (!Mdx1.isRelayFrame(frame)) {
            if (camera != null && CameraLimits.isJpeg(frame)) handleCameraFrame(session, frame) // CAMERA-CORE
            return
        }
        val link = session.relayLink ?: return
        if (relayEnabled()) relay.onFrame(link, frame)
    }

    /** RELAY-ENDPOINT: a text frame over 64 KiB while binary frames may be larger: close 1009, as the reference does. */
    private fun closeTooLarge(session: Session) {
        val wasAuthenticated = synchronized(session) {
            if (session.closing) return
            val counted = session.device != null
            session.closing = true
            session.enqueueClose(CloseCodes.FRAME_TOO_LARGE.toShort(), "Frame too large")
            counted
        }
        if (wasAuthenticated) notifyConnections()
    }

    // ---- v1.5 camera (CAMERA-CORE) ----

    /**
     * Guards [cameraStreamer] and every session's `lastCameraDemand`. The service's `streamStarted` /
     * `streamStopped` are called under it too, so the service always names the phone whose frames are
     * accepted (Node gets that order for free). Safe: the service never calls back into the sessions
     * synchronously (its demand reaches them through [cameraScope]). Lock order: cameraLock → link → service.
     */
    private val cameraLock = Any()

    /** The one phone whose frames go to the consumers (the latest `cameraStatus streaming:true`). */
    @Volatile private var cameraStreamer: Session? = null

    /** Each change of the union becomes `cameraDemand` to the phones that have `camera` (server.ts subscribeDemand). */
    private val cameraDemandWatcher = camera?.let { service ->
        cameraScope.launch { service.demand.collect { broadcastCameraDemand() } }
    }

    private fun cameraEnabled(): Boolean = camera != null && ServerFeatureNames.CAMERA in advertised

    /** Every phone but the streamer is told `want: false`, so only one camera is ever on (server.ts sendCameraDemand). */
    private fun sendCameraDemand(session: Session) {
        val service = camera ?: return
        if (!cameraEnabled() || ServerFeatureNames.CAMERA !in session.clientFeatures || session.device == null || session.closing) return
        synchronized(cameraLock) {
            val demand = service.demand.value
            val streamer = cameraStreamer
            val effective = if (streamer != null && streamer !== session) demand.copy(want = false) else demand
            if (session.lastCameraDemand == effective) return
            session.lastCameraDemand = effective
            send(session, effective.toMessage())
        }
    }

    private fun broadcastCameraDemand() = broadcast(::sendCameraDemand)

    /** [session] stopped streaming, closed or was revoked: the stream ends and the others may stream. */
    private fun stopCameraStreamOf(session: Session) {
        synchronized(cameraLock) {
            if (cameraStreamer !== session) return
            cameraStreamer = null
            camera?.streamStopped()
        }
        broadcastCameraDemand()
    }

    /** server.ts setFeatures: switching the camera off ends any stream; switching it on tells phones the demand. */
    private fun cameraFeaturesChanged() {
        if (camera == null) return
        if (cameraEnabled()) return broadcastCameraDemand()
        synchronized(cameraLock) {
            val had = cameraStreamer != null
            cameraStreamer = null
            sessions.forEach { it.lastCameraDemand = null }
            if (had) camera.streamStopped()
        }
    }

    private fun handleCameraStatus(session: Session, message: ClientMessage.CameraStatus) {
        if (!stillPaired(session)) return
        val service = camera ?: return
        if (!session.cameraStatusLimiter.tryAcquire()) return rateLimitedQuietly(session, "cameraStatus")
        if (!message.streaming) return stopCameraStreamOf(session)
        val facing = CameraFacing.fromWire(message.facing) ?: return
        val device = session.device ?: return
        val previous = synchronized(cameraLock) {
            // A phone revoked or gone since the checks above never becomes the streamer.
            if (session.closing || session.device == null) return
            cameraStreamer.also {
                cameraStreamer = session
                service.streamStarted(CameraSource(device.deviceName, facing))
            }
        }
        if (previous !== session) broadcastCameraDemand()
    }

    /** At most one camera-frame error per second, so a misbehaving stream can't flood the phone. */
    private fun cameraFrameError(session: Session, message: String) {
        val now = clock.nowMillis()
        val last = session.lastCameraErrorAt
        if (last != null && now - last < CameraLimits.FRAME_ERROR_INTERVAL_MS) return
        session.lastCameraErrorAt = now
        sendError(session, ErrorCodes.BAD_MESSAGE, message)
    }

    /** A binary message starting FF D8: one JPEG, accepted only from the streaming phone while a Mac consumer wants video. */
    private fun handleCameraFrame(session: Session, frame: ByteArray) {
        val service = camera ?: return
        if (session !== cameraStreamer || !cameraEnabled() || !service.demand.value.want) return // dropped silently
        if (frame.size > CameraLimits.MAX_CAMERA_FRAME_BYTES) {
            return cameraFrameError(session, "Camera frames must be at most ${CameraLimits.MAX_CAMERA_FRAME_BYTES} bytes")
        }
        if (!session.cameraFrameLimiter.tryAcquire()) return // over 30 fps: dropped silently
        service.frame(frame)
    }

    // ---- v1.6 relay (RELAY-ENDPOINT) ----

    private fun relayEnabled(): Boolean = relay.available && ServerFeatureNames.RELAY in advertised

    /** Makes the session a relay route when both sides have `relay` (after welcome). */
    private fun attachRelay(session: Session) {
        val link = synchronized(session) {
            val device = session.device
            if (session.relayLink != null || !relayEnabled() || device == null || session.closing || RelayWire.FEATURE !in session.clientFeatures) return
            SessionRelayLink(session, device.deviceId, device.deviceName).also { session.relayLink = it }
        }
        relay.attach(link)
    }

    private fun detachRelay(session: Session) {
        val link = synchronized(session) { session.relayLink.also { session.relayLink = null } } ?: return
        relay.detach(link)
    }

    private inner class SessionRelayLink(private val session: Session, override val deviceId: String, override val deviceName: String) : PhoneRelayLink {
        override fun send(message: RelayMessage): Boolean =
            !session.closing && session.outgoing.trySend(Outgoing.Text(RelayCodec.encode(message))).isSuccess

        override fun sendFrame(frame: ByteArray): Boolean = !session.closing && session.outgoing.trySend(Outgoing.Binary(frame)).isSuccess
    }

    private fun handleRelayMessage(session: Session, type: String, message: RelayMessage) {
        if (!stillPaired(session)) return
        val link = session.relayLink ?: return sendError(session, ErrorCodes.FEATURE_DISABLED, "\"$type\" needs \"relay\" in the phone's hello features")
        // Each clipRequest reads the clipboard: rate-limited like presses.
        if (message is RelayMessage.ClipRequest && !session.pressLimiter.tryAcquire()) return rateLimitedQuietly(session, "clipRequest")
        relay.onMessage(link, message)
    }

    private fun onText(session: Session, text: String, scope: CoroutineScope) {
        val parsed = parseClientMessage(text)
        if (session.device == null) {
            val type = when (parsed) {
                is ParseResult.Ok -> typeOf(parsed.message)
                is ParseResult.Relay -> parsed.type
                is ParseResult.Bad -> parsed.type
            }
            if (type != null && type in AUTHENTICATED_TYPES) {
                return fail(session, ErrorCodes.NOT_AUTHENTICATED, "Send hello or pair first", CloseCodes.NOT_AUTHENTICATED)
            }
            if (parsed is ParseResult.Bad) {
                return if (parsed.code == ErrorCodes.UNSUPPORTED_VERSION) {
                    fail(session, ErrorCodes.UNSUPPORTED_VERSION, parsed.reason, CloseCodes.UNSUPPORTED_VERSION)
                } else {
                    fail(session, ErrorCodes.BAD_MESSAGE, parsed.reason, CloseCodes.NOT_AUTHENTICATED)
                }
            }
            when (val message = (parsed as? ParseResult.Ok)?.message) {
                is ClientMessage.Hello -> handleHello(session, message)
                is ClientMessage.Pair -> handlePair(session, message)
                else -> Unit
            }
            return
        }

        val message = when (parsed) {
            is ParseResult.Bad -> return sendError(session, parsed.code, parsed.reason)
            // v1.6 relay (RELAY-ENDPOINT): content checked as wire.ts parseRelayMessage, then the feature, then the link.
            is ParseResult.Relay -> return when (val relayed = decodeRelayMessage(parsed)) {
                is RelayParse.Invalid -> sendError(session, ErrorCodes.BAD_MESSAGE, relayed.reason)
                is RelayParse.Ok ->
                    if (!relayEnabled()) featureDisabled(session, parsed.type, ServerFeatureNames.RELAY) else handleRelayMessage(session, parsed.type, relayed.message)
            }
            is ParseResult.Ok -> parsed.message
        }
        if (message is ClientMessage.Hello || message is ClientMessage.Pair) return sendError(session, ErrorCodes.BAD_MESSAGE, "Already authenticated")
        val type = typeOf(message)
        FEATURE_FOR_MESSAGE[type]?.let { needed -> if (needed !in advertised) return featureDisabled(session, type, needed) }
        when (message) {
            is ClientMessage.Press -> {
                if (message.gesture != Gestures.TAP && ServerFeatureNames.GESTURES !in advertised) {
                    return sendError(session, ErrorCodes.FEATURE_DISABLED, "Hold and double-tap are not enabled on this computer")
                }
                handlePress(session, message, scope)
            }
            is ClientMessage.GetImage -> handleGetImage(session, message.hash)
            is ClientMessage.Slide -> handleSlide(session, message)
            is ClientMessage.SelectProfile -> handleSelectProfile(session, message.id, scope)
            is ClientMessage.CameraStatus -> handleCameraStatus(session, message) // CAMERA-CORE
            else -> handleRemoteInput(session, message)
        }
    }

    private fun featureDisabled(session: Session, type: String, needed: String) =
        sendError(session, ErrorCodes.FEATURE_DISABLED, "\"$type\" needs the \"$needed\" feature, which this computer has not enabled")

    // ---- handshake ----

    private fun handleHello(session: Session, message: ClientMessage.Hello) {
        val device = pairing.authenticate(message.deviceId, message.deviceName, message.token)
        if (device == null) {
            logger.warn("Rejected hello from unpaired or revoked device ${message.deviceId}")
            return fail(session, ErrorCodes.PAIRING_REQUIRED, "This phone is not paired with this computer. Pair again with the code.", CloseCodes.PAIRING_REQUIRED)
        }
        authenticate(session, AuthenticatedDevice(device.deviceId, device.deviceName, device.tokenHash), message.features)
        send(session, ServerMessages.welcome(identity.serverId, identity.serverName, token = null, features = advertised))
        sendInitialState(session)
        markReady(session)
        attachRelay(session) // RELAY-ENDPOINT
        logger.info("\"${device.deviceName}\" connected")
    }

    private fun handlePair(session: Session, message: ClientMessage.Pair) {
        when (val outcome = pairing.pair(message.deviceId, message.deviceName, message.code)) {
            is PairOutcome.BadCode -> {
                logger.warn("Wrong pairing code from \"${message.deviceName}\" (${outcome.attemptsLeft} attempts left before the code rotates)")
                fail(session, ErrorCodes.BAD_CODE, "Wrong pairing code", CloseCodes.BAD_CODE)
            }
            is PairOutcome.Paused -> {
                val seconds = (outcome.retryAfterMillis + 999) / 1000
                logger.warn("Pairing attempt from \"${message.deviceName}\" refused: pairing is paused for $seconds s after repeated wrong codes")
                fail(session, ErrorCodes.TOO_MANY_ATTEMPTS, "Too many wrong codes. Try again in $seconds seconds.", CloseCodes.TOO_MANY_ATTEMPTS)
            }
            PairOutcome.TooManyAttempts -> {
                logger.warn("Too many wrong pairing codes; issued a new code")
                fail(session, ErrorCodes.TOO_MANY_ATTEMPTS, "Too many wrong codes. A new code is shown on the computer.", CloseCodes.TOO_MANY_ATTEMPTS)
            }
            is PairOutcome.Ok -> {
                val device = outcome.device
                authenticate(session, AuthenticatedDevice(device.deviceId, device.deviceName, device.tokenHash), message.features)
                send(session, ServerMessages.welcome(identity.serverId, identity.serverName, token = outcome.token, features = advertised))
                sendInitialState(session)
                markReady(session)
                attachRelay(session) // RELAY-ENDPOINT
                logger.info("Paired \"${device.deviceName}\" (${device.deviceId})")
                events.devicePaired(ConnectedDevice(device.deviceId, device.deviceName))
            }
        }
    }

    private fun authenticate(session: Session, device: AuthenticatedDevice, clientFeatures: List<String>) {
        synchronized(session) {
            if (session.closing) return
            session.device = device
            session.clientFeatures = clientFeatures.toSet()
        }
        notifyConnections()
    }

    /** layout, then (v1.2) the current strip, then the deck list, then (v1.5) the camera demand. */
    private fun sendInitialState(session: Session) {
        sendLayout(session)
        strip?.let { send(session, it.current()) }
        sendProfiles(session)
        sendCameraDemand(session) // CAMERA-CORE
    }

    /**
     * Delivers a broadcast to every authenticated phone. One that has been authenticated but has not
     * had its `welcome` and initial state queued yet gets it right after them ([markReady]): Node's
     * single thread gives the reference that order for free; here the strip / follow watchers and
     * the hub's replay run on other threads.
     */
    private fun broadcast(deliver: (Session) -> Unit) {
        for (session in authenticatedSessions()) {
            val now = synchronized(session) {
                if (!session.ready) session.heldBroadcasts += { deliver(session) }
                session.ready
            }
            if (now) deliver(session)
        }
    }

    /** After `welcome` + the initial state: delivers what was held, in order, then lets broadcasts through. */
    private fun markReady(session: Session) {
        while (true) {
            val held = synchronized(session) {
                if (session.heldBroadcasts.isEmpty()) {
                    session.ready = true
                    return
                }
                session.heldBroadcasts.toList().also { session.heldBroadcasts.clear() }
            }
            held.forEach { it() }
        }
    }

    private fun sendProfiles(session: Session) {
        val decks = profiles ?: return
        send(session, ServerMessages.profiles(decks.activeId(), decks.list()))
    }

    // ---- profiles (v1.4) ----

    private fun handleSelectProfile(session: Session, id: String, scope: CoroutineScope) {
        if (!stillPaired(session)) return
        if (!session.pressLimiter.tryAcquire()) return rateLimitedPresses(session)
        val decks = profiles ?: return sendError(session, ErrorCodes.FEATURE_DISABLED, "Profiles are not available")
        scope.launch {
            // A switch is global: once started it finishes even if this phone disconnects.
            val outcome = withContext(NonCancellable) { decks.select(id) }
            if (outcome is SessionProfiles.Outcome.Failed) {
                sendError(session, if (outcome.unknown) ErrorCodes.UNKNOWN_PROFILE else ErrorCodes.FEATURE_DISABLED, outcome.message)
            }
        }
    }

    private fun sendLayout(session: Session) {
        send(session, ServerMessage.Layout(deck.wire))
        sendKeyStateSnapshot(session)
    }

    // ---- key state (v1.4, KEYSTATE-LIVE) ----

    /** keyState only to clients that render it (server.ts `wantsKeyState`). */
    private fun wantsKeyState(session: Session) = KEY_STATE_FEATURE in session.clientFeatures

    /**
     * The current overrides of this layout's keys, `replace: true` first (server.ts
     * `sendKeyStateSnapshot`). Taken and queued under the session's lock, which broadcasts also take:
     * a broadcast is queued either before the snapshot (and then skipped: the snapshot has it) or
     * after it, never a stale snapshot after a newer broadcast.
     */
    private fun sendKeyStateSnapshot(session: Session) {
        val hub = keyStates ?: return
        if (!wantsKeyState(session)) return
        synchronized(session) {
            session.keyStateReady = true
            hub.snapshotMessages(deck.config.keyIds).forEach { send(session, it) }
        }
    }

    /** Live broadcasts, filtered to the layout's keys, to phones that already have their snapshot. */
    private fun broadcastKeyState(message: ServerMessage.KeyState) {
        val ids = deck.config.keyIds
        val keys = message.keys.filter { (it as? JsonObject)?.get("id")?.let { id -> (id as? JsonPrimitive)?.content } in ids }
        if (keys.isEmpty()) return
        val filtered = message.copy(keys = keys)
        for (session in authenticatedSessions().filter(::wantsKeyState)) {
            synchronized(session) { if (session.keyStateReady) send(session, filtered) }
        }
    }

    private fun pressToggle(session: Session, key: ConfigKey, reply: (Boolean, String?) -> Unit, scope: CoroutineScope) {
        scope.launch(actionDispatcher) {
            val outcome = liveKeys.pressToggle(key)
            reply(outcome.ok, outcome.message)
        }
    }

    // ---- presses ----

    private fun handlePress(session: Session, message: ClientMessage.Press, scope: CoroutineScope) {
        val keyId = message.keyId
        val requestId = message.requestId
        fun reply(ok: Boolean, text: String? = null) =
            send(session, ServerMessage.PressResultDto(requestId, keyId, ok, text?.let(::clampResultMessage)))

        // Re-checked per press so a revoke cuts off a phone that is already connected.
        if (!stillPaired(session)) return
        if (!session.pressLimiter.tryAcquire()) {
            rateLimitedPresses(session)
            return reply(false, "Too many presses, slow down")
        }
        // Strip ids (v1.2) resolve against the *current* strip only; anything else is a profile key.
        val isStripId = keyId.startsWith(STRIP_PREFIX) || keyId.startsWith(FN_PREFIX)
        val route = if (isStripId) {
            when (val target = strip?.resolve(keyId)) {
                is StripTarget.Action -> {
                    if ((message.gesture ?: Gestures.TAP) != Gestures.TAP) return reply(false, "Strip items only react to a tap")
                    KeyRoute.Run(target.action)
                }
                else -> null
            }
        } else {
            deck.config.findKey(keyId)?.let { routeKeyPress(it, message.gesture ?: Gestures.TAP) }
        }
        val action = when (route) {
            is KeyRoute.Done -> return reply(route.ok, route.message)
            is KeyRoute.Toggle -> return pressToggle(session, route.key, ::reply, scope)
            is KeyRoute.Run -> route.action
            null -> {
                sendError(session, ErrorCodes.UNKNOWN_KEY, "No key \"${keyId.take(64)}\" in the current ${if (isStripId) "strip" else "profile"}")
                return reply(false, "This key no longer exists")
            }
        }
        // v1.6 (RELAY-ENDPOINT): "send clipboard / files to another computer" runs in the relay endpoint, not as a process.
        relayActionFor(action, platform)?.let { relayAction ->
            if (!relayEnabled()) return reply(false, RelaySessions.NOT_AVAILABLE)
            scope.launch(actionDispatcher) {
                when (val outcome = relay.runAction(relayAction, session.relayLink)) {
                    is RelayOutcome.Ok -> reply(true, outcome.message)
                    is RelayOutcome.Failed -> {
                        events.keyFailed(KeyFailure(keyId, outcome.message, accessibilityBlocked = false))
                        reply(false, outcome.message)
                    }
                }
            }
            return
        }
        val snippets = snippetTemplates(deck.config.snippets) // D4: this profile's snippets, as of the press
        scope.launch(actionDispatcher) {
            when (val outcome = execution.run(action, snippets)) {
                // No command on this computer: answered, but not a key failure (as in the reference).
                is RunOutcome.Unavailable -> reply(false, outcome.message)
                is RunOutcome.Ran -> {
                    if (!outcome.ok) {
                        logger.warn("Key \"$keyId\" failed: ${outcome.message ?: "unknown error"}")
                        events.keyFailed(KeyFailure(keyId, outcome.message ?: ActionExecution.ACTION_FAILED, outcome.accessibilityBlocked))
                    }
                    reply(outcome.ok, outcome.message)
                }
                is RunOutcome.Threw -> {
                    logger.error("Key \"$keyId\" threw: ${outcome.error.message}")
                    events.keyFailed(KeyFailure(keyId, ActionExecution.ACTION_FAILED, accessibilityBlocked = false))
                    reply(false, ActionExecution.ACTION_FAILED)
                }
            }
        }
    }

    private fun rateLimitedPresses(session: Session) =
        sendError(session, ErrorCodes.RATE_LIMITED, "More than ${ProtocolLimits.MAX_PRESSES_PER_SECOND} presses per second")

    // ---- images, slides, input ----

    private fun handleGetImage(session: Session, hash: String) {
        if (!stillPaired(session)) return
        if (!session.imageLimiter.tryAcquire()) {
            return sendError(session, ErrorCodes.RATE_LIMITED, "More than ${ProtocolLimits.MAX_IMAGE_REQUESTS_PER_SECOND} image requests per second")
        }
        // Only images of the current profile are served.
        val bytes = deck.images.byHash[hash] ?: keyStates?.imageBytes(hash) ?: strip?.imageBytes(hash) ?: return sendError(session, ErrorCodes.UNKNOWN_IMAGE, "No image $hash in the current profile")
        send(session, ServerMessage.Image(hash, IMAGE_MIME, Base64.getEncoder().encodeToString(bytes)))
    }

    private fun handleSlide(session: Session, message: ClientMessage.Slide) {
        if (!stillPaired(session)) return
        if (!session.slideLimiter.tryAcquire()) {
            return sendError(session, ErrorCodes.RATE_LIMITED, "More than ${ProtocolLimits.MAX_SLIDES_PER_SECOND} slides per second")
        }
        if (strip?.slide(message.id, message.value.toDouble()) != true) {
            sendError(session, ErrorCodes.UNKNOWN_KEY, "No slider \"${message.id.take(64)}\" in the current strip")
        }
    }

    /** Checks at arrival (pairing, limits); the injection itself is queued so events keep their order. */
    private fun handleRemoteInput(session: Session, message: ClientMessage) {
        if (!stillPaired(session)) return
        if (remoteInput == null) return sendError(session, ErrorCodes.FEATURE_DISABLED, "Remote input is not available")
        val motion = message is ClientMessage.Pointer || message is ClientMessage.Scroll
        if (!(if (motion) session.motionLimiter else session.inputLimiter).tryAcquire()) {
            return rateLimitedQuietly(session, if (motion) "pointer/scroll" else "click/typing")
        }
        session.usedRemoteInput = true
        // Same answer as the reference helper when its pending queue is full.
        if (session.input.trySend(message).isFailure) sendError(session, ErrorCodes.FEATURE_DISABLED, INPUT_BUSY)
    }

    private suspend fun inject(session: Session, message: ClientMessage) {
        val input = remoteInput ?: return
        val outcome = when (message) {
            is ClientMessage.Pointer -> input.pointer(message.dx.toDouble(), message.dy.toDouble())
            is ClientMessage.Scroll -> input.scroll(message.dx.toDouble(), message.dy.toDouble())
            is ClientMessage.Click -> input.click(
                PointerButton.entries.first { it.wire == message.button },
                ClickState.entries.first { it.wire == message.state },
            )
            is ClientMessage.TypeText -> input.typeText(message.text)
            is ClientMessage.TypeKey -> input.typeKey(message.key, message.modifiers.map { m -> Modifier.entries.first { it.wire == m } })
            else -> InputOutcome.OK
        }
        if (!outcome.ok) sendError(session, ErrorCodes.FEATURE_DISABLED, outcome.message ?: "Remote input failed")
    }

    /** Excess remote input is dropped; RATE_LIMITED is sent at most once per second. */
    private fun rateLimitedQuietly(session: Session, what: String) {
        val now = clock.nowMillis()
        if (session.lastRateLimitedErrorAt != Long.MIN_VALUE && now - session.lastRateLimitedErrorAt < RATE_LIMITED_ERROR_INTERVAL_MS) return
        session.lastRateLimitedErrorAt = now
        sendError(session, ErrorCodes.RATE_LIMITED, "Too many $what messages per second")
    }

    // ---- plumbing ----

    private fun stillPaired(session: Session): Boolean {
        val device = session.device ?: return false
        if (pairing.isStillPaired(device.deviceId, device.tokenHash)) return true
        fail(session, ErrorCodes.PAIRING_REQUIRED, UNPAIRED, CloseCodes.PAIRING_REQUIRED)
        return false
    }

    private fun authenticatedSessions(): List<Session> = sessions.filter { it.device != null && !it.closing }

    private fun notifyConnections() = synchronized(connectionsLock) {
        mutableConnected.value = authenticatedSessions().mapNotNull { s -> s.device?.let { ConnectedDevice(it.deviceId, it.deviceName) } }
        liveKeys.hold(LiveKeyService.HOLD_PHONES, mutableConnected.value.isNotEmpty()) // KEYSTATE-LIVE: readers run only for phones
        clipboardHistory?.hold(dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryService.HOLD_PHONES, mutableConnected.value.isNotEmpty()) // CLIPBOARD
    }

    private fun send(session: Session, message: ServerMessage) {
        session.outgoing.trySend(Outgoing.Text(RemoteProtocol.encode(message)))
    }

    private fun sendError(session: Session, code: String, message: String) = send(session, ServerMessage.Error(code, message))

    /** Sends the error, then closes with [closeCode]; nothing else is processed on this connection. */
    private fun fail(session: Session, code: String, message: String, closeCode: Int) {
        val wasAuthenticated = synchronized(session) {
            if (session.closing) return
            sendError(session, code, message)
            val counted = session.device != null
            session.closing = true
            session.enqueueClose(closeCode.toShort(), code)
            counted
        }
        if (wasAuthenticated) notifyConnections()
    }

    private fun deckOf(config: ProfileConfig, images: ProfileImages): Deck {
        val wire = toWireProfile(config, images.byKey, platform, profileId = profiles?.activeId())
        return Deck(config, images, wire, RemoteProtocol.encode(ServerMessage.Layout(wire)))
    }

    companion object {
        /** What the phase-1 server advertises (remote input needs the user's opt-in in settings.json). */
        val DEFAULT_FEATURES: List<String> = listOf(ServerFeatureNames.GESTURES)

        const val IMAGE_MIME = "image/png"
        const val STRIP_PREFIX = "strip:"
        const val FN_PREFIX = "fn:"

        /** The reference helper's `MAX_PENDING` (remote-input/helper-process.ts). */
        const val MAX_PENDING_INPUT = 512
        const val INPUT_BUSY = "Remote input is busy"

        /** The client feature (hello / pair `features`) of phones that render `keyState`. */
        const val KEY_STATE_FEATURE = "keyState"
        private const val UNPAIRED = "This phone was unpaired on the computer."
        private const val RATE_LIMITED_ERROR_INTERVAL_MS = 1_000L

        private fun typeOf(message: ClientMessage): String = when (message) {
            is ClientMessage.Hello -> "hello"
            is ClientMessage.Pair -> "pair"
            is ClientMessage.Press -> "press"
            is ClientMessage.SelectProfile -> "selectProfile"
            is ClientMessage.Pointer -> "pointer"
            is ClientMessage.Scroll -> "scroll"
            is ClientMessage.Click -> "click"
            is ClientMessage.TypeText -> "typeText"
            is ClientMessage.TypeKey -> "typeKey"
            is ClientMessage.Slide -> "slide"
            is ClientMessage.CameraStatus -> "cameraStatus"
            is ClientMessage.GetImage -> "getImage"
        }
    }
}
