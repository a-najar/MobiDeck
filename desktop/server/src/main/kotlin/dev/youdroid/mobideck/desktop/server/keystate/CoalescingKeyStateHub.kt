package dev.youdroid.mobideck.desktop.server.keystate

import dev.youdroid.mobideck.desktop.server.live.Cancellable
import dev.youdroid.mobideck.desktop.server.live.LiveTimer
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.WireKeyState

/** protocol.ts `MAX_BADGE`. */
const val MAX_KEY_STATE_BADGE = 99_999

private val ICON_NAME = Regex("^[a-z0-9-]{1,32}$")
private val IMAGE_HASH = Regex("^[0-9a-f]{64}$")

private fun clip(text: String): String =
    if (text.length <= KeyStateHub.MAX_KEY_STATE_TEXT) text else text.take(KeyStateHub.MAX_KEY_STATE_TEXT - 1) + "…"

/**
 * Port of `normaliseKeyState` (protocol.ts): truncates texts to [KeyStateHub.MAX_KEY_STATE_TEXT]
 * (UTF-16 units, an ellipsis last), clamps `value` to 0..1 and `badge` to 0..[MAX_KEY_STATE_BADGE],
 * and drops malformed icons / image hashes, so a buggy provider can't put them on the wire.
 */
fun WireKeyState.normalised(): WireKeyState = WireKeyState(
    id = id,
    on = on,
    label = label?.let(::clip),
    caption = caption?.let(::clip),
    icon = icon?.takeIf(ICON_NAME::matches),
    image = image?.takeIf(IMAGE_HASH::matches),
    value = value?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0),
    badge = badge?.coerceIn(0, MAX_KEY_STATE_BADGE),
)

internal fun WireKeyState.isEmptyOverride(): Boolean = this == WireKeyState(id)

/**
 * The real [KeyStateHub] (keystate/hub.ts `createKeyStateHub`): broadcasts are coalesced to one per
 * [minIntervalMs] (latest wins per key; the first change after a quiet spell goes out at once),
 * chunked at [KeyStateHub.MAX_KEY_STATES_PER_MESSAGE].
 *
 * Thread-safe. Two locks, always taken in this order: [delivery] (serialises broadcasts, so
 * listeners hear them in order) then [lock] (the state). Listeners run under [delivery] only, so a
 * listener may read the hub ([snapshot]) and a reader holding its own lock may call [snapshot]
 * without ever waiting for a broadcast. Listeners run on the writer's thread (or [timer]'s) and must
 * not block.
 */
class CoalescingKeyStateHub(
    private val timer: LiveTimer,
    private val now: () -> Long = System::currentTimeMillis,
    private val minIntervalMs: Long = 1_000L / KeyStateHub.MAX_KEY_STATE_MESSAGES_PER_SECOND,
) : KeyStateHub {
    private val delivery = Any()
    private val lock = Any()
    private val states = LinkedHashMap<String, WireKeyState>()
    private val images = HashMap<String, ByteArray>()
    private val pending = LinkedHashMap<String, WireKeyState>()
    private val listeners = mutableListOf<(ServerMessage.KeyState) -> Unit>()
    private var lastFlushAt: Long? = null
    private var scheduled: Cancellable? = null

    override fun set(updates: List<KeyStateUpdate>) = deliver {
        synchronized(lock) {
            for (update in updates) {
                val state = update.state.normalised()
                if (state.isEmptyOverride()) states.remove(state.id) else states[state.id] = state
                val hash = state.image
                if (hash != null && update.imageBytes != null) images[hash] = update.imageBytes
                pending[state.id] = state // latest wins; keeps its first position, like a JS Map
            }
            pruneImages()
            flushOrSchedule()
        }
    }

    override fun clearAll() = deliver {
        synchronized(lock) {
            for (id in states.keys) pending[id] = WireKeyState(id)
            states.clear()
            images.clear()
            flushOrSchedule()
        }
    }

    override fun snapshot(keyIds: Set<String>?): List<WireKeyState> = synchronized(lock) {
        states.values.filter { keyIds == null || it.id in keyIds }
    }

    override fun snapshotMessages(keyIds: Set<String>?): List<ServerMessage.KeyState> {
        val all = snapshot(keyIds)
        if (all.isEmpty()) return emptyList()
        // Only the first message may say replace: later chunks add to it.
        return all.chunked(KeyStateHub.MAX_KEY_STATES_PER_MESSAGE).mapIndexed { i, keys ->
            ServerMessage.KeyState(replace = i == 0, keys = keys.map(WireKeyState::toJson))
        }
    }

    override fun imageBytes(hash: String): ByteArray? = synchronized(lock) { images[hash] }

    override fun subscribe(listener: (ServerMessage.KeyState) -> Unit): AutoCloseable {
        synchronized(lock) { listeners += listener }
        return AutoCloseable { synchronized(lock) { listeners -= listener } }
    }

    override fun close() = synchronized(delivery) {
        synchronized(lock) {
            scheduled?.cancel()
            scheduled = null
            listeners.clear()
        }
    }

    private fun pruneImages() {
        val used = states.values.mapNotNullTo(HashSet()) { it.image }
        images.keys.retainAll(used)
    }

    private class Batch(val messages: List<ServerMessage.KeyState>, val listeners: List<(ServerMessage.KeyState) -> Unit>)

    /** Runs [change] (which takes [lock] and returns what to broadcast) and delivers it, in order. */
    private fun deliver(change: () -> Batch?) = synchronized(delivery) {
        val batch = change() ?: return@synchronized
        for (message in batch.messages) batch.listeners.forEach { it(message) }
    }

    /** Under [lock]: what to send now, or null (nothing pending, or one flush scheduled for when the interval is over). */
    private fun flushOrSchedule(): Batch? {
        if (scheduled != null || pending.isEmpty()) return null
        val wait = lastFlushAt?.let { it + minIntervalMs - now() } ?: 0L
        if (wait <= 0L) return takePending()
        scheduled = timer.schedule(wait) {
            deliver {
                synchronized(lock) {
                    scheduled = null
                    takePending()
                }
            }
        }
        return null
    }

    /** Under [lock]. */
    private fun takePending(): Batch? {
        if (pending.isEmpty()) return null
        lastFlushAt = now()
        val entries = pending.values.toList()
        pending.clear()
        val messages = entries.chunked(KeyStateHub.MAX_KEY_STATES_PER_MESSAGE).map { ServerMessage.KeyState(keys = it.map(WireKeyState::toJson)) }
        return Batch(messages, listeners.toList())
    }
}
