package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.Clock
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

fun clamp01(value: Double): Double = value.coerceIn(0.0, 1.0)

fun roundToStep(value: Double, step: Double): Double = clamp01((value / step).roundToLong() * step)

/**
 * One system slider. Port of `createSliderController` in desktop-companion/src/strip/sliders.ts:
 * - coalesces rapid `slide`s: at most one apply in flight, then only the latest target;
 * - echoes the value ([onValue]) once the finger's latest target has been applied (also after a
 *   failure, so the phone snaps back);
 * - follows changes made on the computer ([reading]), ignoring readings during and right after its
 *   own apply ([READING_GRACE_MS]), which may predate it and would bounce the slider back.
 *
 * Thread-safe: slides arrive from sessions, readings from the monitor's thread.
 */
class SliderController(
    private val spec: SliderSpec,
    private val apply: suspend (target: Double, current: Double) -> Double,
    private val scope: CoroutineScope,
    private val clock: Clock,
    /** The authoritative / estimated value changed: broadcast `sliderValue`. */
    private val onValue: (Double) -> Unit,
    /** A reading made a [SliderSpec.needsReading] slider available for the first time. */
    private val onAvailable: () -> Unit = {},
    private val onError: (String) -> Unit = {},
) {
    private val lock = Any()
    private var current = INITIAL_ESTIMATE
    private var hasReading = false
    private var pending: Double? = null
    private var running: Job? = null
    private var lastApplyAt: Long? = null

    val id: SliderId get() = spec.id
    val step: Double get() = spec.step

    fun value(): Double = synchronized(lock) { current }

    /** Should the strip offer this slider right now? */
    fun available(): Boolean = synchronized(lock) { !spec.needsReading || hasReading }

    fun slide(target: Double) {
        val job = synchronized(lock) {
            if (running != null) {
                pending = clamp01(target)
                return
            }
            // The first slide is taken now, as the reference applies it synchronously: a burst
            // arriving before the coroutine runs must not replace it (only later ones coalesce).
            val first = clamp01(target) to current
            scope.launch(start = CoroutineStart.LAZY) { pump(first) }.also { running = it }
        }
        job.start()
    }

    fun reading(value: Double) {
        var first: Boolean
        val changed = synchronized(lock) {
            first = !hasReading
            hasReading = true
            if (running != null || pending != null) return
            val since = lastApplyAt?.let { clock.nowMillis() - it }
            if (!first && since != null && since < READING_GRACE_MS) return
            val moved = abs(value - current) >= spec.step / 2 || first
            current = clamp01(value)
            moved
        }
        if (first && spec.needsReading) onAvailable()
        if (changed) onValue(value())
    }

    /** Returns when no apply is running (tests, shutdown). */
    suspend fun idle() {
        while (true) {
            val job = synchronized(lock) { running } ?: return
            job.join()
        }
    }

    private suspend fun pump(first: Pair<Double, Double>) {
        var next: Pair<Double, Double>? = first
        while (true) {
            val (target, from) = next ?: break
            val applied = try {
                clamp01(apply(target, from))
            } catch (e: CancellationException) {
                synchronized(lock) { running = null }
                throw e
            } catch (e: Exception) {
                onError("${spec.id.wire}: ${e.message ?: "failed"}")
                null
            }
            next = synchronized(lock) {
                applied?.let { current = it }
                lastApplyAt = clock.nowMillis()
                val queued = pending
                pending = null
                if (queued == null) running = null
                queued?.let { it to current }
            }
        }
        onValue(value())
    }

    companion object {
        /** Readings this soon after an apply may predate it; they'd bounce the slider back. */
        const val READING_GRACE_MS = 1_500L
        const val INITIAL_ESTIMATE = 0.5
    }
}
