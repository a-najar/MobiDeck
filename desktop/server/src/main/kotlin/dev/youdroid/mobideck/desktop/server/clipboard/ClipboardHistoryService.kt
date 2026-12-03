package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateHub
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateUpdate
import dev.youdroid.mobideck.protocol.WireKeyState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/**
 * The polling half of the v1.4 clipboard history (port of `createClipboardHistory` in
 * desktop-companion/src/clipboard/history.ts) for one run of the server; the switch and the items
 * live in [store].
 *
 * - Polls [clipboard] only while the history is on and held (a phone is connected: [HOLD_PHONES]),
 *   every [pollMs]. A platform with a change count answers cheap unchanged polls; one without is
 *   compared by text. Concealed (password manager) and over-long copies are never kept.
 * - A generation counter is bumped whenever polling stops, so a read already in flight can't add an
 *   item afterwards.
 * - Publishes ≤ 24-char previews ([ClipboardHistoryRules.preview], never the full text) of the keys
 *   whose tap action is `pasteClip` to [hub], only changes; clears them when the history is off, the
 *   key is gone, or on [close].
 * - Switching the history off or on (any change of `enabled`, from the window through [store]) also
 *   forgets the last change count / text, so the copy on the clipboard is read again.
 *
 * Thread-safe: the session threads call [setProfile] / [hold], the store's state is observed on [scope].
 */
class ClipboardHistoryService(
    private val store: ClipboardHistoryStore,
    private val clipboard: Clipboard?,
    private val hub: KeyStateHub,
    private val scope: CoroutineScope,
    private val pollMs: Long = clipboard?.pollIntervalMs ?: Clipboard.DEFAULT_POLL_MS,
) {
    private val lock = Any()
    private var keys: Map<String, Int> = emptyMap()

    /** What each key currently shows (key id → preview); only changes go to the hub. */
    private val shown = LinkedHashMap<String, String>()
    private val holds = mutableSetOf<String>()
    private var lastChangeCount: Long? = null
    private var lastText: String? = null
    private var generation = 0L
    private var closed = false
    private var pollJob: Job? = null
    private var lastEnabled: Boolean? = null

    // Every change of the switch or the items (window, record, clear) re-syncs polling and previews.
    private val watcher: Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        store.state.collect { state ->
            synchronized(lock) {
                if (lastEnabled != null && lastEnabled != state.settings.enabled) forgetLastSeen()
                lastEnabled = state.settings.enabled
                syncLocked()
                publishLocked()
            }
        }
    }

    /** The keys whose tap pastes a clipboard item, from the deck phones now get. */
    fun setProfile(config: ProfileConfig) = synchronized(lock) {
        keys = pasteClipKeys(config)
        publishLocked()
    }

    fun hold(reason: String, active: Boolean) = synchronized(lock) {
        if (active) holds += reason else holds -= reason
        syncLocked()
    }

    /** Forgets the items, clears the previews and stops polling for good (the server stopped). */
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            holds.clear()
            syncLocked()
            publishLocked()
        }
        watcher.cancel()
        store.clear()
    }

    private fun running(): Boolean = !closed && clipboard != null && holds.isNotEmpty() && store.state.value.settings.enabled

    private fun forgetLastSeen() {
        lastChangeCount = null
        lastText = null
    }

    private fun syncLocked() {
        if (running()) {
            if (pollJob?.isActive != true) pollJob = scope.launch { pollLoop() }
            return
        }
        pollJob?.cancel()
        pollJob = null
        generation++
    }

    private suspend fun pollLoop() {
        val source = clipboard ?: return
        while (true) {
            val (started, since) = synchronized(lock) {
                if (!running()) return
                generation to lastChangeCount
            }
            val snapshot = try {
                source.poll(since, ClipboardHistoryRules.MAX_CLIP_TEXT)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // A busy pasteboard or a killed helper: retried on the next tick.
            }
            if (snapshot != null) {
                val keep = synchronized(lock) { if (started == generation && running()) accept(snapshot) else null }
                // Recorded outside the lock: the store's state change comes back through [watcher].
                keep?.let(store::record)
            }
            delay(pollMs)
        }
    }

    /** history.ts `accept`: the text to record, or null (unchanged, concealed, too long, blank). */
    private fun accept(snapshot: ClipboardSnapshot): String? {
        val count = snapshot.changeCount
        if (count != null) {
            if (count == lastChangeCount) return null
            lastChangeCount = count
        } else if (snapshot.text == lastText && !snapshot.concealed) {
            return null
        }
        lastText = if (snapshot.concealed) null else snapshot.text
        val text = snapshot.text
        if (snapshot.concealed || snapshot.tooLong || !ClipboardHistoryRules.isKeepable(text)) return null
        return text
    }

    private fun publishLocked() {
        val state = store.state.value
        val active = state.settings.enabled && !closed
        val updates = mutableListOf<KeyStateUpdate>()
        for ((id, index) in keys) {
            val preview = (if (active) state.items.getOrNull(index) else null)?.let(ClipboardHistoryRules::preview)
            if (preview.isNullOrEmpty()) {
                if (shown.remove(id) != null) updates += KeyStateUpdate.clear(id)
            } else if (shown[id] != preview) {
                shown[id] = preview
                updates += KeyStateUpdate(WireKeyState(id, label = preview))
            }
        }
        for (id in shown.keys.toList()) {
            if (id !in keys) {
                shown.remove(id)
                updates += KeyStateUpdate.clear(id)
            }
        }
        if (updates.isNotEmpty()) hub.set(updates)
    }

    companion object {
        /** The hold reason while at least one phone is connected (server.ts `hold('phones', …)`). */
        const val HOLD_PHONES = "phones"
    }
}

/** Key id → history index, for the keys whose TAP action pastes a clipboard item (history.ts `pasteClipKeys`). */
fun pasteClipKeys(config: ProfileConfig): Map<String, Int> {
    val out = LinkedHashMap<String, Int>()
    for (page in config.pages) {
        for (key in page.keys) {
            val action = key.action ?: continue
            if ((action["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "pasteClip") continue
            val index = (action["index"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: continue
            out[key.id] = index.toInt()
        }
    }
    return out
}
