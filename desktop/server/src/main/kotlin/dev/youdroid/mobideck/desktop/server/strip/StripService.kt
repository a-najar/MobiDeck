package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.follow.FrontmostApp
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.follow.sameApp
import dev.youdroid.mobideck.desktop.server.session.ProfileImages
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.protocol.ServerMessage
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** A frontmost app's icon: PNG bytes (≤ 256 px) and their SHA-256, served by `getImage`. */
class AppIcon(val hash: String, val bytes: ByteArray)

/** What the sessions are told when the strip changes. Called from any thread. */
interface StripListener {
    fun strip(message: ServerMessage.Strip)

    fun sliderValue(id: String, value: Double)
}

/** What a `strip:*` / `fn:*` id does on the current strip. */
sealed interface StripTarget {
    data class Action(val action: JsonObject, val label: String) : StripTarget

    data class Slider(val slider: SliderId) : StripTarget
}

/** For the desktop window's preview. */
data class StripPreview(
    val message: ServerMessage.Strip,
    val source: RegionSource,
    /** Whether the frontmost-app watcher runs (a phone is connected or the window asked). */
    val watching: Boolean,
)

/**
 * The Touch strip as the server sees it: the current strip (for the frontmost app), the bindings
 * `press` / `slide` resolve against, and the watchers that only run while someone holds the strip
 * (phones, the window's preview). Port of `createStripService` in desktop-companion/src/strip/
 * service.ts. All OS access is injected: [frontmost] (a hub subscriber), [levels] and [loadAppIcon].
 *
 * Thread-safe; listeners are called outside the lock, from the thread that caused the change.
 */
class StripService(
    private val platform: Platform,
    private val levels: LevelControl = NoLevelControl,
    private val frontmost: FrontmostApp? = null,
    /** The icon of the app at `path`, or null if it has none. */
    private val loadAppIcon: suspend (path: String) -> AppIcon? = { null },
    /** Runs slider applies and icon loads (never on the caller's thread). */
    private val scope: CoroutineScope,
    private val clock: Clock = SystemClock,
    private val logger: ServerLogger = ServerLogger.SILENT,
) : StripApi {
    private val lock = Any()
    private val watchLock = Any()
    private val listeners = CopyOnWriteArraySet<StripListener>()
    private val holders = mutableSetOf<String>()
    private var config: StripConfig = StripConfig.DEFAULT
    private var imageKeys: Map<String, String> = emptyMap()
    private var app: FrontmostAppInfo? = null
    private var watching = false
    private var closed = false

    /** App path → icon (null: it has none); least recently used first. */
    private val icons = object : LinkedHashMap<String, AppIcon?>(ICON_CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AppIcon?>?): Boolean = size > ICON_CACHE_SIZE
    }
    private val iconLoads = mutableSetOf<Job>()

    private val sliders: Map<SliderId, SliderController> = levels.sliders.associate { spec ->
        val wireId = "${StripIds.STRIP_PREFIX}${spec.id.wire}"
        spec.id to SliderController(
            spec = spec,
            apply = { target, current -> levels.apply(spec.id, target, current) },
            scope = scope,
            clock = clock,
            onValue = { value -> sliderChanged(wireId, value) },
            onAvailable = ::recompose,
            onError = { logger.warn("Slider $it") },
        )
    }

    private var composed: ComposedStrip
    private var lastKey: String
    private val mutablePreview: MutableStateFlow<StripPreview>

    init {
        composed = compose()
        lastKey = structureKey(composed.message)
        mutablePreview = MutableStateFlow(StripPreview(composed.message, composed.source, watching = false))
    }

    /** The window's preview: the strip as phones see it now, where its app region came from, and whether it follows the app in front. */
    override val preview: StateFlow<StripPreview> = mutablePreview.asStateFlow()

    override fun holdPreview(active: Boolean) = hold(HOLD_WINDOW, active)

    /** The strip to send now (slider values are current). */
    fun current(): ServerMessage.Strip = synchronized(lock) { compose().message }

    /** `strip:*` / `fn:*` → what it does, against the CURRENT strip only. */
    fun resolve(id: String): StripTarget? = synchronized(lock) {
        if (id.startsWith(StripIds.FN_PREFIX)) {
            if (!composed.message.functionKeys) return null
            val action = functionKeyAction(id) ?: return null
            return StripTarget.Action(action, id.removePrefix(StripIds.FN_PREFIX).uppercase())
        }
        when (val binding = composed.bindings[id]) {
            null -> null
            is StripBinding.Slider -> StripTarget.Slider(binding.slider)
            is StripBinding.Action -> StripTarget.Action(binding.action, binding.label)
        }
    }

    /** Applies a slide; false when [id] is not a slider of the current strip. */
    fun slide(id: String, value: Double): Boolean {
        val binding = synchronized(lock) { composed.bindings[id] } as? StripBinding.Slider ?: return false
        sliders[binding.slider]?.slide(value)
        return true
    }

    fun setProfile(config: ProfileConfig, images: ProfileImages = ProfileImages.NONE) = setProfile(stripConfigOf(config), images.byKey)

    fun setProfile(config: StripConfig?, imageKeys: Map<String, String>) {
        synchronized(lock) {
            this.config = config ?: StripConfig.DEFAULT
            this.imageKeys = imageKeys
        }
        updateWatching()
        recompose()
    }

    /** Watchers run while at least one holder is active (phones, the window's preview). */
    fun hold(reason: String, active: Boolean) {
        synchronized(lock) { if (active) holders += reason else holders -= reason }
        updateWatching()
    }

    /** How many listeners are subscribed (tests: nothing leaks after a stop or a failed start). */
    internal val listenerCount: Int get() = listeners.size

    fun subscribe(listener: StripListener): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    /** Bytes of a frontmost-app icon this service served (for `getImage`). */
    fun imageBytes(hash: String): ByteArray? = synchronized(lock) { icons.values.firstOrNull { it?.hash == hash }?.bytes }

    /** Returns when no slider apply or icon load is running (tests). */
    suspend fun idle() {
        val loads = synchronized(lock) { iconLoads.toList() }
        loads.joinAll()
        sliders.values.forEach { it.idle() }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            holders.clear()
        }
        updateWatching()
        listeners.clear()
    }

    // ---------------------------------------------------------------------------------------------

    /** Under [lock]. */
    private fun compose(): ComposedStrip {
        val sliderStates = sliders.filterValues { it.available() }.mapValues { (_, c) -> SliderState(c.value(), c.step) }
        val appImage = app?.path?.let { icons[it]?.hash }
        return composeStrip(ComposeInput(config, platform, app, appImage, imageKeys, sliderStates))
    }

    private fun recompose() {
        val changed = synchronized(lock) {
            composed = compose()
            mutablePreview.value = StripPreview(composed.message, composed.source, watching)
            val key = structureKey(composed.message)
            if (key == lastKey) return
            lastKey = key
            composed.message
        }
        listeners.forEach { it.strip(changed) }
    }

    private fun sliderChanged(wireId: String, value: Double) {
        val offered = synchronized(lock) {
            mutablePreview.value = StripPreview(compose().message, composed.source, watching)
            composed.bindings.containsKey(wireId)
        }
        if (offered) listeners.forEach { it.sliderValue(wireId, value) }
    }

    private fun onFrontmost(next: FrontmostAppInfo) {
        val load = synchronized(lock) {
            if (closed || sameApp(app, next)) return
            app = next
            val path = next.path ?: return@synchronized null
            if (icons.containsKey(path)) {
                icons[path] // refreshes its LRU position
                null
            } else {
                path
            }
        }
        // The app's strip first (with its cached icon, if any), then once more when its icon arrives.
        recompose()
        load?.let(::loadIcon)
    }

    private fun loadIcon(path: String) {
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val icon = try {
                loadAppIcon(path)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val current = synchronized(lock) {
                icons[path] = icon
                !closed && app?.path == path
            }
            if (current) recompose()
        }
        synchronized(lock) { iconLoads += job }
        job.invokeOnCompletion { synchronized(lock) { iconLoads -= job } }
        job.start()
    }

    private fun updateWatching(): Unit = synchronized(watchLock) {
        val want = synchronized(lock) { holders.isNotEmpty() && !closed && config.enabled }
        if (want == synchronized(lock) { watching }) return
        synchronized(lock) { watching = want }
        if (want) {
            frontmost?.start(::onFrontmost)
            levels.start { reading -> reading.forEach { (id, value) -> sliders[id]?.reading(value) } }
        } else {
            frontmost?.stop()
            levels.stop()
        }
        synchronized(lock) { mutablePreview.value = mutablePreview.value.copy(watching = want) }
    }

    companion object {
        const val ICON_CACHE_SIZE = 32
        const val HOLD_PHONES = "phones"
        const val HOLD_WINDOW = "window"

        /** The strip message with slider values blanked: what decides whether a new `strip` is due. */
        fun structureKey(message: ServerMessage.Strip): String {
            val controls = message.controls.map { control ->
                val obj = control as? JsonObject ?: return@map control
                if (obj["kind"]?.jsonPrimitive?.content == "slider") JsonObject(obj + ("value" to JsonPrimitive(0))) else obj
            }
            return RemoteProtocol.encode(message.copy(controls = controls))
        }
    }
}
