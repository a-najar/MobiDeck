package dev.youdroid.mobideck.domain.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** One computer connection: a stable local [id] (the rail tab) and its own [DeckRemote]. */
class ComputerSession internal constructor(val id: String, val remote: DeckRemote) {
    /** The address this session last dialled; null for a fresh session that hasn't dialled yet. */
    internal var dialed: DesktopEndpoint? = null

    /** The connected desktop (with its server id after `welcome`), else what was dialled. */
    val endpoint: DesktopEndpoint? get() = remote.state.value.endpointOrNull() ?: dialed

    internal val isBlank: Boolean get() = endpoint == null
}

/** A rail tab: [status] drives the dot; [canRelay] = connected and the desktop advertises `relay`. */
data class Computer(
    val id: String,
    val name: String,
    val serverId: String?,
    val status: ComputerStatus,
    val hasDeck: Boolean,
    val canRelay: Boolean,
)

enum class ComputerStatus { Connected, Reconnecting, Offline }

sealed interface ConnectOutcome {
    data class Started(val computerId: String) : ConnectOutcome

    /** [ComputerConnections.MAX_COMPUTERS] are connected or connecting; one must go first. */
    data object Full : ConnectOutcome
}

/**
 * v1.6: the phone stays connected to up to [maxComputers] computers at once, each with its own
 * [DeckRemote] (own socket, own reconnect). One of them is *active*: its deck is showing, and
 * [active] — the remote every screen talks to — forwards to it.
 *
 * Sessions have stable local ids so a tab doesn't move when `welcome` reveals the server id; a
 * computer is matched by server id when both sides know it, otherwise by address.
 *
 * Threading: call from one thread (the app's main thread), like [DeckRemote].
 */
class ComputerConnections(
    private val newRemote: () -> DeckRemote,
    private val store: PairingStore,
    private val maxComputers: Int = MAX_COMPUTERS,
) {
    private val mutableSessions = MutableStateFlow<List<ComputerSession>>(emptyList())
    val sessions: StateFlow<List<ComputerSession>> = mutableSessions.asStateFlow()

    private val mutableActive = MutableStateFlow<ComputerSession?>(null)
    val activeSession: StateFlow<ComputerSession?> = mutableActive.asStateFlow()

    /** Most recently active first, for picking the next tab when one goes away. */
    private val recency = ArrayList<String>()
    private var nextId = 0

    private val proxy = ActiveDeckRemote(activeSession)

    /** The active computer's remote. Never changes identity, so ViewModels can hold it. */
    val active: DeckRemote get() = proxy

    /** The tabs, in the order they were added. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val computers: Flow<List<Computer>> = sessions.flatMapLatest { list ->
        if (list.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(list.map { session -> combine(session.remote.state, session.remote.serverFeatures) { state, features -> session.summary(state, features) } }) { it.toList() }
        }
    }

    /** True while nothing has been dialled (the first launch, or after every computer was removed). */
    val isEmpty: Boolean get() = mutableSessions.value.all { it.isBlank }

    /**
     * Connects to [endpoint] and makes it active. A computer that already has a tab is reused (and
     * redialled if it isn't connected); the others stay connected.
     */
    fun connect(endpoint: DesktopEndpoint): ConnectOutcome {
        val session = find(endpoint) ?: blankActive() ?: newSession() ?: return ConnectOutcome.Full
        activate(session)
        if (!session.remote.state.value.isLive()) {
            session.dialed = endpoint
            session.remote.connect(endpoint)
        }
        return ConnectOutcome.Started(session.id)
    }

    /** A fresh, active session that hasn't dialled anything (for the QR pairing flow), or null when full. */
    fun open(): ComputerSession? {
        val session = blankActive() ?: newSession() ?: return null
        activate(session)
        return session
    }

    fun switchTo(id: String) {
        mutableSessions.value.firstOrNull { it.id == id }?.let(::activate)
    }

    /** Closes the connection and removes the tab. The pairing is kept: it reconnects on next launch. */
    fun disconnect(id: String) = remove(id, forget = false)

    /** Closes the connection, removes the tab and forgets the token and the remembered computer. */
    fun forget(id: String) = remove(id, forget = true)

    /** Removes every other tab for [serverId] (e.g. an old "needs pairing" tab after a fresh QR pairing). */
    fun dropDuplicatesOf(id: String, serverId: String) {
        mutableSessions.value
            .filter { it.id != id && it.endpoint?.serverId.equals(serverId, ignoreCase = true) }
            .forEach { remove(it.id, forget = false) }
    }

    /** On launch: reconnect every remembered computer that has a token (up to the cap), most recent active. */
    fun reconnectRemembered() {
        val remembered = store.rememberedComputers().filter { store.tokenFor(it) != null }.take(maxComputers)
        val started = remembered.mapNotNull { (connect(it) as? ConnectOutcome.Started)?.computerId }
        started.firstOrNull()?.let(::switchTo)
    }

    private fun remove(id: String, forget: Boolean) {
        val session = mutableSessions.value.firstOrNull { it.id == id } ?: return
        val endpoint = session.endpoint
        session.remote.disconnect()
        if (forget && endpoint != null) store.forget(endpoint)
        mutableSessions.value = mutableSessions.value - session
        recency.remove(id)
        if (mutableActive.value === session) {
            val next = recency.firstNotNullOfOrNull { rid -> mutableSessions.value.firstOrNull { it.id == rid } }
            setActive(next)
        }
    }

    private fun find(endpoint: DesktopEndpoint): ComputerSession? =
        mutableSessions.value.firstOrNull { session -> session.endpoint?.let { it.sameComputerAs(endpoint) } == true }

    private fun blankActive(): ComputerSession? = mutableActive.value?.takeIf { it.isBlank }

    /** A new session, evicting the least recently used offline tab when all slots are taken. */
    private fun newSession(): ComputerSession? {
        if (mutableSessions.value.size >= maxComputers) evictOffline()
        if (mutableSessions.value.size >= maxComputers) return null
        val session = ComputerSession("computer-${++nextId}", newRemote())
        mutableSessions.value = mutableSessions.value + session
        return session
    }

    private fun evictOffline() {
        val offline = recency.reversed().firstNotNullOfOrNull { id ->
            mutableSessions.value.firstOrNull { it.id == id && !it.remote.state.value.isLive() }
        } ?: mutableSessions.value.firstOrNull { it.id !in recency && !it.remote.state.value.isLive() }
        offline?.let { remove(it.id, forget = false) }
    }

    private fun activate(session: ComputerSession) {
        recency.remove(session.id)
        recency.add(0, session.id)
        if (mutableActive.value !== session) setActive(session)
    }

    private fun setActive(session: ComputerSession?) {
        mutableActive.value = session
        proxy.onSwitched(session?.remote)
    }

    companion object {
        /** protocol/v1.6-plan.md: up to 3 computers at once. */
        const val MAX_COMPUTERS = 3
    }
}

private fun ComputerSession.summary(state: ConnectionState, features: Set<String>): Computer {
    val connected = state as? ConnectionState.Connected
    val name = when (state) {
        is ConnectionState.Connected -> state.serverName
        is ConnectionState.Reconnecting -> state.serverName
        else -> endpoint?.name.orEmpty()
    }
    return Computer(
        id = id,
        name = name,
        serverId = endpoint?.serverId,
        status = when (state) {
            is ConnectionState.Connected -> ComputerStatus.Connected
            is ConnectionState.Reconnecting, is ConnectionState.Connecting -> ComputerStatus.Reconnecting
            else -> ComputerStatus.Offline
        },
        hasDeck = state is ConnectionState.Connected || state is ConnectionState.Reconnecting,
        canRelay = connected != null && ServerFeatures.RELAY in features,
    )
}

/** Connected, reconnecting or dialling: leave it alone. */
private fun ConnectionState.isLive(): Boolean =
    this is ConnectionState.Connected || this is ConnectionState.Reconnecting || this is ConnectionState.Connecting

internal fun ConnectionState.endpointOrNull(): DesktopEndpoint? = when (this) {
    is ConnectionState.Connected -> endpoint
    is ConnectionState.Reconnecting -> endpoint
    is ConnectionState.NeedsPairing -> endpoint
    is ConnectionState.Failed -> endpoint
    is ConnectionState.Connecting -> endpoint
    ConnectionState.Idle -> null
}

/** Same server id when both are known (addresses change); otherwise the same address. */
internal fun DesktopEndpoint.sameComputerAs(other: DesktopEndpoint): Boolean {
    val mine = serverId
    val theirs = other.serverId
    if (mine != null && theirs != null) return mine.equals(theirs, ignoreCase = true)
    return host.equals(other.host, ignoreCase = true) && port == other.port
}
