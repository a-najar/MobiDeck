package dev.youdroid.mobideck.desktop.server.follow

import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * One frontmost-app watcher, many listeners. Port of desktop-companion/src/follow/shared-frontmost.ts.
 *
 * The Touch strip and follow-the-frontmost-app both need to know which app is in front. A
 * [FrontmostApp] has exactly one listener and spawns one helper process, so the companion wraps the
 * single real source in this hub and hands each consumer its own [subscriber]. The real source runs
 * while at least one subscriber is started.
 *
 * A subscriber that starts while the source already knows the frontmost app gets that app replayed
 * through [later] — never synchronously, since the server starts watchers in the middle of
 * authenticating a phone, before it sent `welcome`. A replay is skipped when a newer app arrived in
 * the meantime or the subscriber stopped.
 */
class FrontmostHub(
    private val source: FrontmostApp?,
    private val later: Executor = DEFAULT_LATER,
) {
    private inner class Entry(val listener: (FrontmostAppInfo) -> Unit)

    private val lock = Any()
    private val active = LinkedHashSet<Entry>()
    private var current: FrontmostAppInfo? = null
    private var running = false

    /** A new independent subscriber, or null when there is no real source (unsupported OS). */
    fun subscriber(): FrontmostApp? {
        if (source == null) return null
        return object : FrontmostApp {
            private var entry: Entry? = null

            override fun start(onChange: (FrontmostAppInfo) -> Unit) {
                val mine = Entry(onChange)
                val known = synchronized(lock) {
                    entry?.let(active::remove)
                    entry = mine
                    active += mine
                    current
                }
                sync()
                if (known != null) {
                    later.execute {
                        val still = synchronized(lock) { entry === mine && mine in active && current === known }
                        if (still) mine.listener(known)
                    }
                }
            }

            override fun stop() {
                synchronized(lock) {
                    entry?.let(active::remove)
                    entry = null
                }
                sync()
            }
        }
    }

    private fun onChange(app: FrontmostAppInfo) {
        val targets = synchronized(lock) {
            current = app
            active.toList()
        }
        targets.forEach { it.listener(app) }
    }

    /** Serialises start / stop of the real source (subscribers start and stop from several threads). */
    private val syncLock = Any()

    private fun sync(): Unit = synchronized(syncLock) {
        val real = source ?: return
        val change = synchronized(lock) {
            val want = active.isNotEmpty()
            if (want == running) return
            running = want
            want
        }
        // Keep `current` on stop: the source itself won't re-report an unchanged app.
        if (change) real.start(::onChange) else real.stop()
    }

    companion object {
        private val DEFAULT_LATER: Executor by lazy {
            Executors.newSingleThreadExecutor { r -> Thread(r, "mobideck-frontmost-replay").apply { isDaemon = true } }
        }
    }
}
