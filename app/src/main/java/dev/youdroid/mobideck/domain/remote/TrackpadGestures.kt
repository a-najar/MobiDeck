package dev.youdroid.mobideck.domain.remote

import kotlin.math.hypot

/** What a trackpad gesture means for the desktop. Distances are in dp (the UI converts). */
sealed interface TrackpadAction {
    /** One finger moved (also while dragging). [dtMs] feeds [PointerAcceleration]. */
    data class Move(val dxDp: Float, val dyDp: Float, val dtMs: Long) : TrackpadAction

    /** Two fingers moved: finger motion, not yet turned into scroll direction. */
    data class Scroll(val dxDp: Float, val dyDp: Float) : TrackpadAction

    data class Click(val button: PointerButton, val state: ClickState) : TrackpadAction
}

/**
 * Turns raw touches on the trackpad surface into [TrackpadAction]s, like a laptop touchpad:
 *
 * - one finger moves the pointer; a quick tap without moving is a left click;
 * - press and hold still for [HOLD_MS], then drag: left button down, moves, up on lift;
 * - two fingers moving scroll; a quick two-finger tap without moving is a right click;
 * - extra fingers are ignored, and after a two-finger gesture nothing happens until all are up.
 *
 * Pure and single-threaded: the UI feeds it touch events with their timestamps, and calls
 * [holdElapsed] when [holdDeadline] passes with no event in between.
 */
class TrackpadGestureRecognizer {

    private class Finger(val id: Long, var x: Float, var y: Float)

    private sealed interface Phase {
        data object Idle : Phase

        class One(
            val finger: Finger,
            val startX: Float,
            val startY: Float,
            val downAt: Long,
            var lastAt: Long,
            var moved: Boolean = false,
            var dragging: Boolean = false,
        ) : Phase

        class Two(
            val first: Finger,
            val second: Finger,
            val startedAt: Long,
            val startX: Float,
            val startY: Float,
            var lastX: Float,
            var lastY: Float,
            var scrolling: Boolean = false,
        ) : Phase

        /** Fingers are lifting after a two-finger gesture (or a cancelled one). */
        data object Lifting : Phase
    }

    private var phase: Phase = Phase.Idle
    private val down = mutableSetOf<Long>()

    /** True while the left button is held for a drag. */
    val isDragging: Boolean get() = (phase as? Phase.One)?.dragging == true

    /** When [holdElapsed] should be called, or null when no hold is pending. */
    val holdDeadline: Long?
        get() = (phase as? Phase.One)?.takeIf { !it.moved && !it.dragging }?.let { it.downAt + HOLD_MS }

    fun down(id: Long, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        down += id
        when (val p = phase) {
            Phase.Idle -> phase = Phase.One(Finger(id, x, y), x, y, timeMs, timeMs)
            is Phase.One -> if (!p.dragging) {
                val second = Finger(id, x, y)
                val cx = (p.finger.x + x) / 2
                val cy = (p.finger.y + y) / 2
                phase = Phase.Two(p.finger, second, timeMs, cx, cy, cx, cy)
            }
            is Phase.Two, Phase.Lifting -> Unit
        }
        return emptyList()
    }

    fun move(id: Long, x: Float, y: Float, timeMs: Long): List<TrackpadAction> = when (val p = phase) {
        is Phase.One -> if (p.finger.id == id) moveOne(p, x, y, timeMs) else emptyList()
        is Phase.Two -> moveTwo(p, id, x, y)
        Phase.Idle, Phase.Lifting -> emptyList()
    }

    fun up(id: Long, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        down -= id
        val out = when (val p = phase) {
            is Phase.One -> if (p.finger.id == id) upOne(p, x, y, timeMs) else emptyList()
            is Phase.Two -> if (id == p.first.id || id == p.second.id) upTwo(p, timeMs) else emptyList()
            Phase.Idle, Phase.Lifting -> emptyList()
        }
        if (down.isEmpty()) phase = Phase.Idle
        return out
    }

    /** The hold timer fired: if the finger is still down and still, start a drag. */
    fun holdElapsed(timeMs: Long): List<TrackpadAction> {
        val p = phase as? Phase.One ?: return emptyList()
        if (p.moved || p.dragging || timeMs - p.downAt < HOLD_MS) return emptyList()
        p.dragging = true
        return listOf(TrackpadAction.Click(PointerButton.Left, ClickState.Down))
    }

    /** The gesture was taken away (e.g. the pane closed): never leave the button down. */
    fun cancel(): List<TrackpadAction> {
        val wasDragging = isDragging
        phase = Phase.Idle
        down.clear()
        return if (wasDragging) listOf(TrackpadAction.Click(PointerButton.Left, ClickState.Up)) else emptyList()
    }

    private fun moveOne(p: Phase.One, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (!p.moved && !p.dragging && hypot(x - p.startX, y - p.startY) < TOUCH_SLOP_DP) return emptyList()
        p.moved = true
        val dx = x - p.finger.x
        val dy = y - p.finger.y
        val dt = timeMs - p.lastAt
        p.finger.x = x
        p.finger.y = y
        p.lastAt = timeMs
        return if (dx == 0f && dy == 0f) emptyList() else listOf(TrackpadAction.Move(dx, dy, dt))
    }

    private fun moveTwo(p: Phase.Two, id: Long, x: Float, y: Float): List<TrackpadAction> {
        val finger = when (id) {
            p.first.id -> p.first
            p.second.id -> p.second
            else -> return emptyList()
        }
        finger.x = x
        finger.y = y
        val cx = (p.first.x + p.second.x) / 2
        val cy = (p.first.y + p.second.y) / 2
        if (!p.scrolling && hypot(cx - p.startX, cy - p.startY) < TOUCH_SLOP_DP) return emptyList()
        p.scrolling = true
        val dx = cx - p.lastX
        val dy = cy - p.lastY
        p.lastX = cx
        p.lastY = cy
        return if (dx == 0f && dy == 0f) emptyList() else listOf(TrackpadAction.Scroll(dx, dy))
    }

    private fun upOne(p: Phase.One, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        val out = mutableListOf<TrackpadAction>()
        if (p.moved || p.dragging) out += moveOne(p, x, y, timeMs)
        when {
            p.dragging -> out += TrackpadAction.Click(PointerButton.Left, ClickState.Up)
            !p.moved && timeMs - p.downAt <= TAP_MAX_MS -> out += TrackpadAction.Click(PointerButton.Left, ClickState.Click)
        }
        phase = Phase.Idle
        return out
    }

    private fun upTwo(p: Phase.Two, timeMs: Long): List<TrackpadAction> {
        phase = Phase.Lifting
        val tapped = !p.scrolling && timeMs - p.startedAt <= TWO_FINGER_TAP_MAX_MS
        return if (tapped) listOf(TrackpadAction.Click(PointerButton.Right, ClickState.Click)) else emptyList()
    }

    companion object {
        /** Finger travel that turns a touch into a move (dp). */
        const val TOUCH_SLOP_DP = 8f

        /** Longest touch that still counts as a tap (ms). */
        const val TAP_MAX_MS = 250L

        /** Hold still this long, then drag (ms). */
        const val HOLD_MS = 450L

        /** Longest two-finger touch that still counts as a right click (ms). */
        const val TWO_FINGER_TAP_MAX_MS = 300L
    }
}
