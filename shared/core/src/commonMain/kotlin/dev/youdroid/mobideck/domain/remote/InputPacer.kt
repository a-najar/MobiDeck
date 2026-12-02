package dev.youdroid.mobideck.domain.remote

/**
 * Keeps `click` / `typeText` / `typeKey` under the desktop's limit (PROTOCOL.md v1.4: 30 per
 * second together; the excess is DROPPED by the server). A soft-keyboard edit can produce a burst
 * well above that — autocorrect or delete-word sends up to [RemoteTyping.MAX_BACKSPACES]
 * Backspaces plus the new text at once — so messages over the budget are queued, in order, and
 * released as the sliding window allows instead of being lost on the computer.
 *
 * Adjacent queued items may be combined by [merge] (e.g. two `typeText`s), which keeps a backlog
 * short. Pure: the caller passes the clock and does the sending. Not thread-safe.
 */
class InputPacer<T>(
    private val maxPerWindow: Int = MAX_PER_SECOND,
    private val windowMs: Long = WINDOW_MS,
    private val maxQueued: Int = MAX_QUEUED,
    private val merge: (queued: T, next: T) -> T? = { _, _ -> null },
) {
    private val sentAt = ArrayDeque<Long>()
    private val queue = ArrayDeque<T>()

    val queued: Int get() = queue.size

    /** Adds [item] behind anything already waiting; returns what may be sent now, in order. */
    fun offer(item: T, nowMs: Long): List<T> {
        val last = queue.lastOrNull()
        val merged = last?.let { merge(it, item) }
        when {
            merged != null -> queue[queue.lastIndex] = merged
            queue.size < maxQueued -> queue.addLast(item)
            else -> Unit // a backlog this long means the link is gone; don't grow without bound
        }
        return release(nowMs)
    }

    /** Everything the window allows right now, oldest first. */
    fun release(nowMs: Long): List<T> {
        while (sentAt.isNotEmpty() && nowMs - sentAt.first() >= windowMs) sentAt.removeFirst()
        val out = mutableListOf<T>()
        while (queue.isNotEmpty() && sentAt.size < maxPerWindow) {
            out += queue.removeFirst()
            sentAt.addLast(nowMs)
        }
        return out
    }

    /** How long until [release] can hand out the next queued item; null when nothing waits. */
    fun msUntilNext(nowMs: Long): Long? {
        if (queue.isEmpty()) return null
        if (sentAt.size < maxPerWindow) return 0L
        return (sentAt.first() + windowMs - nowMs).coerceAtLeast(0L)
    }

    fun clear() {
        queue.clear()
        sentAt.clear()
    }

    companion object {
        /** Below the desktop's 30/s so network jitter bunching messages together can't trip it. */
        const val MAX_PER_SECOND = 25
        const val WINDOW_MS = 1_000L
        const val MAX_QUEUED = 256
    }
}
