package dev.youdroid.mobideck.domain.remote

/** Which relative motion a [Motion] is (PROTOCOL.md v1.4 `pointer` / `scroll`). */
enum class MotionKind { Pointer, Scroll }

data class Motion(val kind: MotionKind, val dx: Float, val dy: Float)

/**
 * Coalesces relative moves to at most one send per [intervalMs] (PROTOCOL.md v1.4: clients send
 * ≤ 60 motion messages per second). Deltas are summed, never dropped, so the pointer ends up
 * exactly where the finger says. Pure: the caller passes the clock and does the sending.
 * Not thread-safe; callers serialise access.
 */
class MotionCoalescer(private val intervalMs: Long = INTERVAL_MS) {
    private var pointerX = 0f
    private var pointerY = 0f
    private var scrollX = 0f
    private var scrollY = 0f
    private var lastSentAt: Long? = null

    /** Adds a move; returns what to send now (empty while the interval hasn't passed). */
    fun offer(kind: MotionKind, dx: Float, dy: Float, nowMs: Long): List<Motion> {
        when (kind) {
            MotionKind.Pointer -> { pointerX += dx; pointerY += dy }
            MotionKind.Scroll -> { scrollX += dx; scrollY += dy }
        }
        return if (msUntilDue(nowMs) == 0L) drain(nowMs) else emptyList()
    }

    /** How long until the next send is allowed (0 = now). */
    fun msUntilDue(nowMs: Long): Long {
        val last = lastSentAt ?: return 0L
        return (last + intervalMs - nowMs).coerceAtLeast(0L)
    }

    val hasPending: Boolean get() = pointerX != 0f || pointerY != 0f || scrollX != 0f || scrollY != 0f

    /** Everything accumulated, regardless of the interval (before a click, or when the timer fires). */
    fun drain(nowMs: Long): List<Motion> {
        val out = buildList {
            if (pointerX != 0f || pointerY != 0f) add(Motion(MotionKind.Pointer, pointerX, pointerY))
            if (scrollX != 0f || scrollY != 0f) add(Motion(MotionKind.Scroll, scrollX, scrollY))
        }
        clearDeltas()
        if (out.isNotEmpty()) lastSentAt = nowMs
        return out
    }

    fun clear() {
        clearDeltas()
        lastSentAt = null
    }

    private fun clearDeltas() {
        pointerX = 0f
        pointerY = 0f
        scrollX = 0f
        scrollY = 0f
    }

    companion object {
        /** ceil(1000 / [RemoteInputRules.MAX_MOTION_MESSAGES_PER_SECOND]): 17 ms → at most 58.8 sends/s. */
        val INTERVAL_MS: Long = (1000 + RemoteInputRules.MAX_MOTION_MESSAGES_PER_SECOND - 1L) / RemoteInputRules.MAX_MOTION_MESSAGES_PER_SECOND
    }
}
