package dev.youdroid.mobideck.desktop.server.catalog

/**
 * Short-lived allow-list of paths the app got from its own native open dialog. "Open file or
 * folder…" only accepts a path from here, so nothing else can point a key at an arbitrary path.
 * Reference: desktop-companion/src/picked-paths.ts (same TTL and size). Thread-safe; pure apart from
 * the injected clock.
 */
class PickedPaths(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = TTL_MILLIS,
    private val max: Int = MAX_ENTRIES,
) {
    private data class Entry(val picked: PickedPath, val at: Long)

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun remember(picked: PickedPath) {
        prune()
        entries.remove(picked.path) // re-insert: newest last
        entries[picked.path] = Entry(picked.copy(), nowMillis())
        while (entries.size > max) entries.remove(entries.keys.first())
    }

    /** The remembered entry for exactly this path, if it hasn't expired. */
    @Synchronized
    fun find(path: String): PickedPath? {
        prune()
        return entries[path]?.picked?.copy()
    }

    private fun prune() {
        val now = nowMillis()
        entries.entries.removeAll { now - it.value.at > ttlMillis }
    }

    companion object {
        const val TTL_MILLIS = 10L * 60 * 1000
        const val MAX_ENTRIES = 16
    }
}
