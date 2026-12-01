package dev.youdroid.mobideck.testing

import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.TouchStrip
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/** In-memory [PairingStore] with the same keying rules as the SharedPreferences one. */
class InMemoryPairingStore(override val deviceId: String = "device-1") : PairingStore {
    private val tokens = HashMap<String, String>()
    private val serverIds = HashMap<String, String>()
    private var last: DesktopEndpoint? = null

    override fun tokenFor(endpoint: DesktopEndpoint): String? =
        (endpoint.serverId ?: serverIds[endpoint.address])?.let(tokens::get)

    override fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String) {
        tokens[serverId] = token
        rememberServer(endpoint, serverId)
    }

    override fun rememberServer(endpoint: DesktopEndpoint, serverId: String) {
        serverIds[endpoint.address] = serverId
        last = endpoint.copy(serverId = serverId)
    }

    override fun forget(endpoint: DesktopEndpoint) {
        (endpoint.serverId ?: serverIds[endpoint.address])?.let(tokens::remove)
    }

    override fun lastEndpoint(): DesktopEndpoint? = last
}

/** In-memory [KeyImageCache] that counts reads, so tests can prove the cache was consulted. */
class InMemoryKeyImageCache : KeyImageCache {
    val entries = ConcurrentHashMap<String, ByteArray>() // touched from the I/O dispatcher
    private val readCount = AtomicInteger()
    val reads: Int get() = readCount.get()

    override fun get(hash: String): ByteArray? {
        readCount.incrementAndGet()
        return entries[hash]
    }

    override fun put(hash: String, bytes: ByteArray) {
        entries[hash] = bytes
    }
}

/** Records intents; tests drive [state] and [results] directly. */
class FakeDeckRemote : DeckRemote {
    val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = mutableState
    val results = MutableSharedFlow<PressResult>(extraBufferCapacity = 8)
    override val pressResults: Flow<PressResult> = results
    val images = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    override val keyImages: StateFlow<Map<String, ByteArray>> = images
    val mutableStrip = MutableStateFlow<TouchStrip?>(null)
    override val strip: StateFlow<TouchStrip?> = mutableStrip
    val slides = mutableListOf<Pair<String, Float>>()

    override fun slide(id: String, value: Float) {
        slides += id to value
    }

    val connected = mutableListOf<DesktopEndpoint>()
    val pairedCodes = mutableListOf<String>()
    val pressed = mutableListOf<String>()
    var disconnects = 0

    override fun connect(endpoint: DesktopEndpoint) {
        connected += endpoint
    }

    override fun pair(code: String) {
        pairedCodes += code
    }

    override fun press(keyId: String) {
        pressed += keyId
    }

    override fun disconnect() {
        disconnects++
        mutableState.value = ConnectionState.Idle
    }
}

/** Emits [desktops]; tracks whether anyone is currently collecting (i.e. discovery is running). */
class FakeDesktopDiscovery(private val desktops: List<DesktopEndpoint>) : DesktopDiscovery {
    var activeCollectors = 0
        private set

    override fun discover(): Flow<List<DesktopEndpoint>> = MutableStateFlow(desktops)
        .onStart { activeCollectors++ }
        .onCompletion { activeCollectors-- }
}

class InMemoryDeckPreferences : dev.youdroid.mobideck.domain.remote.DeckPreferences {
    override val stripPosition = kotlinx.coroutines.flow.MutableStateFlow(dev.youdroid.mobideck.domain.remote.StripPosition.Bottom)
    override fun setStripPosition(position: dev.youdroid.mobideck.domain.remote.StripPosition) { stripPosition.value = position }
    override val hapticStrength = kotlinx.coroutines.flow.MutableStateFlow(dev.youdroid.mobideck.domain.remote.HapticStrength.Medium)
    override fun setHapticStrength(strength: dev.youdroid.mobideck.domain.remote.HapticStrength) { hapticStrength.value = strength }
    override val releaseClick = kotlinx.coroutines.flow.MutableStateFlow(true)
    override fun setReleaseClick(enabled: Boolean) { releaseClick.value = enabled }
}
