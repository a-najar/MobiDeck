package dev.youdroid.mobideck.testing

import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyModifier
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.PointerButton
import dev.youdroid.mobideck.domain.remote.ShowPageHint
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.DiscoveryState
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.domain.remote.PressResult
import dev.youdroid.mobideck.domain.remote.TouchStrip
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.incrementAndFetch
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
    private val remembered = ArrayList<DesktopEndpoint>()

    override fun tokenFor(endpoint: DesktopEndpoint): String? =
        (endpoint.serverId ?: serverIds[endpoint.address])?.let(tokens::get)

    override fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String) {
        tokens[serverId] = token
        rememberServer(endpoint, serverId)
    }

    override fun rememberServer(endpoint: DesktopEndpoint, serverId: String) {
        serverIds[endpoint.address] = serverId
        remembered.removeAll { it.serverId == serverId }
        remembered.add(0, endpoint.copy(serverId = serverId))
    }

    override fun forget(endpoint: DesktopEndpoint) {
        val serverId = endpoint.serverId ?: serverIds[endpoint.address] ?: return
        tokens.remove(serverId)
        remembered.removeAll { it.serverId == serverId }
    }

    override fun rememberedComputers(): List<DesktopEndpoint> = remembered.toList()
}

/** The app with one computer slot already open on [remote] (what the single-computer tests drive). */
fun singleComputer(remote: DeckRemote, store: PairingStore = InMemoryPairingStore()): ComputerConnections =
    ComputerConnections({ remote }, store).also { it.open() }

/** In-memory [KeyImageCache] that counts reads, so tests can prove the cache was consulted. */
class InMemoryKeyImageCache : KeyImageCache {
    // Touched from the I/O dispatcher: copy-on-write map + atomic counter keep it thread-safe
    // without JVM-only collections, so the fakes compile for every target.
    private val store = AtomicReference<Map<String, ByteArray>>(emptyMap())
    private val readCount = AtomicInt(0)
    val entries: Map<String, ByteArray> get() = store.load()
    val reads: Int get() = readCount.load()

    override fun get(hash: String): ByteArray? {
        readCount.incrementAndFetch()
        return store.load()[hash]
    }

    override fun put(hash: String, bytes: ByteArray) {
        while (true) {
            val current = store.load()
            if (store.compareAndSet(current, current + (hash to bytes))) return
        }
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

    // ---- v1.4: tests drive these flows and read the recorded intents below ----
    val mutableServerFeatures = MutableStateFlow<Set<String>>(emptySet())
    override val serverFeatures: StateFlow<Set<String>> = mutableServerFeatures
    val mutableKeyStates = MutableStateFlow<Map<String, KeyStateOverride>>(emptyMap())
    override val keyStates: StateFlow<Map<String, KeyStateOverride>> = mutableKeyStates
    val hints = MutableSharedFlow<ShowPageHint>(extraBufferCapacity = 8)
    override val showPageHints: Flow<ShowPageHint> = hints
    val mutableProfiles = MutableStateFlow<DeckProfiles?>(null)
    override val profiles: StateFlow<DeckProfiles?> = mutableProfiles

    /** Every press with its gesture, in order ([pressed] keeps just the ids). */
    val gesturePresses = mutableListOf<Pair<String, KeyGesture>>()
    val selectedProfiles = mutableListOf<String>()
    /** Remote input as readable lines: "pointer 1.0,2.0", "click Left Click", "text hi", "key Cmd+a". */
    val inputs = mutableListOf<String>()

    override fun selectProfile(profileId: String) {
        selectedProfiles += profileId
    }

    override fun movePointer(dx: Float, dy: Float) {
        inputs += "pointer $dx,$dy"
    }

    override fun scroll(dx: Float, dy: Float) {
        inputs += "scroll $dx,$dy"
    }

    override fun click(button: PointerButton, state: ClickState) {
        inputs += "click $button $state"
    }

    override fun typeText(text: String) {
        inputs += "text $text"
    }

    override fun typeKey(key: String, modifiers: Set<KeyModifier>) {
        inputs += "key " + (modifiers.map { it.name } + key).joinToString("+")
    }

    // ---- v1.5 camera ----
    val mutableCameraDemand = MutableStateFlow(dev.youdroid.mobideck.domain.remote.CameraDemand.NONE)
    override val cameraDemand: StateFlow<dev.youdroid.mobideck.domain.remote.CameraDemand> = mutableCameraDemand
    /** Every cameraStatus as "streaming front" / "stopped back". */
    val cameraStatuses = ConcurrentList<String>()
    val cameraFrames = ConcurrentList<ByteArray>()
    /** Tests flip this to simulate a backed-up socket. */
    @Volatile var acceptFrames = true

    override fun setCameraStreaming(streaming: Boolean, facing: dev.youdroid.mobideck.domain.remote.CameraFacing) {
        cameraStatuses += (if (streaming) "streaming " else "stopped ") + facing.wire
    }

    override fun sendCameraFrame(jpeg: ByteArray): Boolean {
        if (!acceptFrames) return false
        cameraFrames += jpeg
        return true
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

    override fun press(keyId: String, gesture: KeyGesture) {
        pressed += keyId
        gesturePresses += keyId to gesture
    }

    override fun disconnect() {
        disconnects++
        mutableState.value = ConnectionState.Idle
    }
}

/**
 * Emits [desktops]; tracks whether anyone is currently collecting (i.e. discovery is running) and
 * how often a browse was started. Set [state] to report something else (e.g. a refused local network).
 */
class FakeDesktopDiscovery(desktops: List<DesktopEndpoint>) : DesktopDiscovery {
    val state = MutableStateFlow<DiscoveryState>(DiscoveryState.Browsing(desktops))
    var activeCollectors = 0
        private set
    var browsesStarted = 0
        private set

    override fun discover(): Flow<DiscoveryState> = state
        .onStart { activeCollectors++; browsesStarted++ }
        .onCompletion { activeCollectors-- }
}

class InMemoryDeckPreferences : dev.youdroid.mobideck.domain.remote.DeckPreferences {
    override val stripPosition = kotlinx.coroutines.flow.MutableStateFlow(dev.youdroid.mobideck.domain.remote.StripPosition.Bottom)
    override fun setStripPosition(position: dev.youdroid.mobideck.domain.remote.StripPosition) { stripPosition.value = position }
    override val hapticStrength = kotlinx.coroutines.flow.MutableStateFlow(dev.youdroid.mobideck.domain.remote.HapticStrength.Medium)
    override fun setHapticStrength(strength: dev.youdroid.mobideck.domain.remote.HapticStrength) { hapticStrength.value = strength }
    override val releaseClick = kotlinx.coroutines.flow.MutableStateFlow(true)
    override fun setReleaseClick(enabled: Boolean) { releaseClick.value = enabled }
    override val followFrontmostApp = kotlinx.coroutines.flow.MutableStateFlow(true)
    override fun setFollowFrontmostApp(enabled: Boolean) { followFrontmostApp.value = enabled }
}
