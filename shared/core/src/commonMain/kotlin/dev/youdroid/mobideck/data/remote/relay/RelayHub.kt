package dev.youdroid.mobideck.data.remote.relay

import kotlin.time.TimeSource
import dev.youdroid.mobideck.domain.remote.ClipboardRequest
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.domain.remote.ComputerSession
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.RelayFrame
import dev.youdroid.mobideck.domain.remote.RelayLink
import dev.youdroid.mobideck.domain.remote.RelayListener
import dev.youdroid.mobideck.domain.remote.RelayTransfer
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Connects the [RelayRouter] to the live computer connections: listens to each connection's relay
 * traffic, tells the router which computers are connected with `relay`, and runs the resume timer.
 *
 * Threading: [scope] must be the connections' single thread (the app's main thread), so router
 * calls from listeners, flows and the UI never overlap.
 */
class RelayHub internal constructor(
    private val connections: ComputerConnections,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    resumeWindowMs: Long,
) : ComputerRelay {

    constructor(connections: ComputerConnections, scope: CoroutineScope) :
        this(connections, scope, monotonicMillis(), RelayRouter.RESUME_WINDOW_MS)

    private var links: Map<String, RelayLink> = emptyMap()
    private var listening: List<ComputerSession> = emptyList()
    private var expiry: Job? = null

    private val outbound = object : RelayOutbound {
        override fun sendText(serverId: String, json: String) = links[serverId]?.sendRelayText(json) ?: false
        override fun sendFrame(serverId: String, frame: RelayFrame) = links[serverId]?.sendRelayFrame(frame) ?: false
        override fun queuedBytes(serverId: String) = links[serverId]?.queuedBytes ?: 0L
    }

    private val router = RelayRouter(outbound, nowMs, resumeWindowMs = resumeWindowMs)

    private val mutableTransfers = MutableStateFlow<List<RelayTransfer>>(emptyList())
    override val transfers: StateFlow<List<RelayTransfer>> = mutableTransfers.asStateFlow()

    private val mutableClipboardRequests = MutableStateFlow<List<ClipboardRequest>>(emptyList())
    override val clipboardRequests: StateFlow<List<ClipboardRequest>> = mutableClipboardRequests.asStateFlow()

    init {
        router.onChange = {
            mutableTransfers.value = router.transfers
            mutableClipboardRequests.value = router.clipboardRequests
        }
        scope.launch { followConnections() }
    }

    override fun requestClipboard(fromServerId: String, toServerId: String) = router.requestClipboard(fromServerId, toServerId)

    override fun cancelTransfer(transferId: String) = router.cancelTransfer(transferId)

    override fun queuedBytes(): Long = links.values.sumOf { it.queuedBytes }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun followConnections() {
        connections.sessions
            .onEach(::listenTo)
            .flatMapLatest { sessions ->
                if (sessions.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    combine(sessions.map { session -> combine(session.remote.state, session.remote.serverFeatures) { state, features -> relayEntry(session, state, features) } }) { entries ->
                        entries.filterNotNull()
                    }
                }
            }
            .collect { entries ->
                links = entries.associate { it.peer.serverId to it.link }
                router.updatePeers(entries.map { it.peer }.distinctBy { it.serverId })
                scheduleExpiry()
            }
    }

    private fun listenTo(sessions: List<ComputerSession>) {
        (listening - sessions.toSet()).forEach { it.remote.relay?.setRelayListener(null) }
        (sessions - listening.toSet()).forEach { session -> session.remote.relay?.setRelayListener(listenerFor(session)) }
        listening = sessions
    }

    private fun listenerFor(session: ComputerSession) = object : RelayListener {
        override fun onRelayText(json: String) {
            serverIdOf(session)?.let { router.onText(it, json) }
        }

        override fun onRelayFrame(frame: RelayFrame) {
            serverIdOf(session)?.let { router.onFrame(it, frame) }
        }
    }

    private fun serverIdOf(session: ComputerSession): String? =
        (session.remote.state.value as? ConnectionState.Connected)?.endpoint?.serverId

    private class RelayEntry(val peer: RelayPeer, val link: RelayLink)

    private fun relayEntry(session: ComputerSession, state: ConnectionState, features: Set<String>): RelayEntry? {
        val connected = state as? ConnectionState.Connected ?: return null
        val serverId = connected.endpoint.serverId ?: return null
        val link = session.remote.relay ?: return null
        if (ServerFeatures.RELAY !in features) return null
        return RelayEntry(RelayPeer(serverId, connected.serverName), link)
    }

    /** One timer for the earliest paused transfer; re-armed after every change in who is connected. */
    private fun scheduleExpiry() {
        expiry?.cancel()
        val deadline = router.nextDeadlineMs() ?: return
        expiry = scope.launch {
            delay((deadline - nowMs()).coerceAtLeast(0))
            expiry = null
            router.expire()
            scheduleExpiry()
        }
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
    }
}

/** Milliseconds on a monotonic clock (multiplatform stand-in for `System.nanoTime() / 1e6`). */
private fun monotonicMillis(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}
