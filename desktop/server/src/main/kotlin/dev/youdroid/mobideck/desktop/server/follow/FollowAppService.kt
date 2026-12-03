package dev.youdroid.mobideck.desktop.server.follow

import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.protocol.ServerMessage
import java.util.concurrent.CopyOnWriteArraySet

/**
 * v1.4 follow-the-frontmost-app: turns "this app came to the front" into a `showPage` hint for
 * phones. Port of `createFollowAppService` in desktop-companion/src/follow/service.ts.
 *
 * - [setProfile] receives every applied profile; its `followApps` block (or none) is the map.
 * - While held (a phone is connected), watch [frontmost] (a [FrontmostHub] subscriber shared with
 *   the strip) and emit `showPage` when the app changes to one that maps to a page different from
 *   the last hint. Never repeat the same hint.
 * - Matching is that of touchStrip.apps (name / bundle id / exe, case-insensitive), first entry wins;
 *   apps without an entry go to `defaultPage` when there is one, else the phone stays put.
 * - `enabled: false` (or no entries and no default page) → the watcher doesn't run.
 * - When the last holder lets go, the last hint is forgotten, so a phone that connects later gets the
 *   page of the app in front at that moment.
 */
class FollowAppService(private val frontmost: FrontmostApp? = null) {
    private val lock = Any()
    private val watchLock = Any()
    private val listeners = CopyOnWriteArraySet<(ServerMessage.ShowPage) -> Unit>()
    private val holders = mutableSetOf<String>()
    private var follow: FollowAppsConfig? = null
    private var pageIds: Set<String> = emptySet()
    private var watching = false
    private var closed = false
    private var lastHint: String? = null

    fun setProfile(config: ProfileConfig) {
        synchronized(lock) {
            follow = followAppsOf(config)
            pageIds = config.pages.map { it.id }.toSet()
            // A new mapping doesn't move the phone by itself; the next app switch does.
            if (lastHint != null && lastHint !in pageIds) lastHint = null
        }
        updateWatching()
    }

    fun hold(reason: String, active: Boolean) {
        synchronized(lock) { if (active) holders += reason else holders -= reason }
        updateWatching()
    }

    /** How many listeners are subscribed (tests: nothing leaks after a stop or a failed start). */
    internal val listenerCount: Int get() = listeners.size

    fun subscribe(listener: (ServerMessage.ShowPage) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            holders.clear()
        }
        updateWatching()
        listeners.clear()
    }

    private fun onApp(app: FrontmostAppInfo) {
        val message = synchronized(lock) {
            val pageId = pageForApp(follow, app) ?: return
            if (pageId == lastHint || pageId !in pageIds) return
            lastHint = pageId
            ServerMessage.ShowPage(pageId, REASON_APP, clip(app.name.trim(), MAX_HINT_APP).ifEmpty { null })
        }
        listeners.forEach { it(message) }
    }

    private fun updateWatching(): Unit = synchronized(watchLock) {
        val want = synchronized(lock) {
            val config = follow
            !closed && holders.isNotEmpty() && config != null && config.enabled && (config.apps.isNotEmpty() || config.defaultPage != null)
        }
        if (want == watching) return
        watching = want
        if (want) {
            frontmost?.start(::onApp)
        } else {
            frontmost?.stop()
            synchronized(lock) { lastHint = null }
        }
    }

    companion object {
        /** PROTOCOL.md: `showPage.app` is display-only, at most 64 chars. */
        const val MAX_HINT_APP = 64
        const val REASON_APP = "app"

        /** Cuts to [max] UTF-16 units without leaving half a surrogate pair. */
        fun clip(text: String, max: Int): String {
            if (text.length <= max) return text
            return text.take(if (text[max - 1].isHighSurrogate()) max - 1 else max)
        }
    }
}
