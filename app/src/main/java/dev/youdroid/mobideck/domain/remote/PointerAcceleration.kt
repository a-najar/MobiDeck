package dev.youdroid.mobideck.domain.remote

import kotlin.math.hypot

/**
 * The trackpad's acceleration curve, like a laptop touchpad: slow finger moves map almost 1:1, so
 * you can hit a small target, and fast flicks are amplified, so a phone-sized pad can cross a big
 * monitor. Pure and density-free: input is in dp, output in desktop logical pixels (before the
 * desktop's own pointer-speed setting).
 *
 * gain(speed) = MIN_GAIN below [SLOW_DP_PER_MS], MAX_GAIN above [FAST_DP_PER_MS], and a smoothstep
 * between, so the gain is continuous and never decreases as the finger speeds up.
 */
object PointerAcceleration {
    /** Pixels per dp at gain 1. */
    const val BASE_PX_PER_DP = 1.5f
    const val MIN_GAIN = 1f
    const val MAX_GAIN = 4f

    /** 50 dp/s and slower: precise. */
    const val SLOW_DP_PER_MS = 0.05f

    /** 1500 dp/s and faster: full gain. */
    const val FAST_DP_PER_MS = 1.5f

    /** Used when two events carry the same timestamp. */
    const val FALLBACK_FRAME_MS = 8L

    /** Scroll is linear: content should follow the fingers, not fly away from them. */
    const val SCROLL_PX_PER_DP = 2f

    fun gain(speedDpPerMs: Float): Float {
        if (!speedDpPerMs.isFinite() || speedDpPerMs <= SLOW_DP_PER_MS) return MIN_GAIN
        if (speedDpPerMs >= FAST_DP_PER_MS) return MAX_GAIN
        val t = (speedDpPerMs - SLOW_DP_PER_MS) / (FAST_DP_PER_MS - SLOW_DP_PER_MS)
        val smooth = t * t * (3f - 2f * t)
        return MIN_GAIN + (MAX_GAIN - MIN_GAIN) * smooth
    }

    /** One finger move of ([dxDp], [dyDp]) over [dtMs] → desktop pixels. */
    fun pointerDelta(dxDp: Float, dyDp: Float, dtMs: Long): Pair<Float, Float> {
        if (!dxDp.isFinite() || !dyDp.isFinite()) return 0f to 0f
        val dt = if (dtMs > 0) dtMs else FALLBACK_FRAME_MS
        val scale = BASE_PX_PER_DP * gain(hypot(dxDp, dyDp) / dt)
        return dxDp * scale to dyDp * scale
    }

    /**
     * Two-finger drag → `scroll` deltas. Natural scrolling, like a touchpad: fingers moving up
     * reveal what's below, i.e. scroll towards the end of the document (wire dy > 0).
     */
    fun scrollDelta(dxDp: Float, dyDp: Float): Pair<Float, Float> {
        if (!dxDp.isFinite() || !dyDp.isFinite()) return 0f to 0f
        return -dxDp * SCROLL_PX_PER_DP to -dyDp * SCROLL_PX_PER_DP
    }
}
