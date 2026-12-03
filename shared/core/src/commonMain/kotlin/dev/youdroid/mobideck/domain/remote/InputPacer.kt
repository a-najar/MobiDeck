package dev.youdroid.mobideck.domain.remote

/**
 * Keeps `click` / `typeText` / `typeKey` under the desktop's limit (PROTOCOL.md v1.4: 30 per
 * second together; the excess is DROPPED by the server). A soft-keyboard edit can produce a burst
 * well above that — autocorrect or delete-word sends up to [RemoteTyping.MAX_BACKSPACES]
 * Backspaces plus the new text at once — so messages over the budget are queued, in order, and
 * released as the sliding window allows instead of being lost on the computer.
 *
 * A backlog drains EVENLY, one item per `windowMs / maxPerWindow`, never as a second burst: the
 * desktop counts arrivals, not send times, so if the first burst reached it late (a busy server, a
 * slow link) a second burst released the instant the phone's window slid would still find most of
 * the first one in the desktop's window, and everything over its 30 would be dropped (seen on a slow
 * Windows CI runner). Spacing the backlog leaves the late arrivals time to age out.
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
    private val spacingMs = windowMs / maxPerWindow

    /** True from the moment an item had to wait until the queue is empty again. */
    private var draining = false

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
            if (draining && sentAt.isNotEmpty() && nowMs - sentAt.last() < spacingMs) break
            out += queue.removeFirst()
            sentAt.addLast(nowMs)
        }
        draining = queue.isNotEmpty()
        return out
    }

    /** How long until [release] can hand out the next queued item; null when nothing waits. */
    fun msUntilNext(nowMs: Long): Long? {
        if (queue.isEmpty()) return null
        val windowRoom = if (sentAt.size < maxPerWindow) nowMs else sentAt.first() + windowMs
        val spaced = if (draining && sentAt.isNotEmpty()) sentAt.last() + spacingMs else nowMs
        return (maxOf(windowRoom, spaced) - nowMs).coerceAtLeast(0L)
    }

    fun clear() {
        queue.clear()
        sentAt.clear()
        draining = false
    }

    companion object {
        /** Below the desktop's 30/s so network jitter bunching messages together can't trip it. */
        const val MAX_PER_SECOND = 25
        const val WINDOW_MS = 1_000L
        const val MAX_QUEUED = 256
    }
}
