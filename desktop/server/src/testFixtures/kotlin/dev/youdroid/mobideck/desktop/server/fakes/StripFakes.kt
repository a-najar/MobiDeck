package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.follow.FrontmostApp
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.strip.LevelControl
import dev.youdroid.mobideck.desktop.server.strip.LevelsReading
import dev.youdroid.mobideck.desktop.server.strip.SliderId
import dev.youdroid.mobideck.desktop.server.strip.SliderSpec

// Phase 3 STRIP-FOLLOW owns this file.

/**
 * Dry-run [LevelControl]: never changes the real volume or brightness. Records every [apply] in
 * [applied]; [emit] plays a monitor reading. By default absolute sliders that echo the target.
 */
class RecordingLevelControl(
    override val sliders: List<SliderSpec> = listOf(SliderSpec(SliderId.Brightness, step = 0.01), SliderSpec(SliderId.Volume, step = 0.01)),
) : LevelControl {
    val applied: MutableList<Pair<SliderId, Double>> = java.util.Collections.synchronizedList(mutableListOf())

    /** What [apply] echoes; defaults to the target. */
    var echo: (SliderId, Double, Double) -> Double = { _, target, _ -> target }

    var starts = 0
        private set
    var stops = 0
        private set
    private var listener: ((LevelsReading) -> Unit)? = null

    val watching: Boolean get() = listener != null

    override fun start(onReading: (LevelsReading) -> Unit) {
        starts++
        listener = onReading
    }

    override fun stop() {
        stops++
        listener = null
    }

    override suspend fun apply(id: SliderId, target: Double, current: Double): Double {
        applied += id to target
        return echo(id, target, current)
    }

    /** A monitor line; ignored while not started (like a stopped helper). */
    fun emit(reading: LevelsReading) {
        listener?.invoke(reading)
    }
}

/** A [FrontmostApp] switched by hand with [bringToFront]; never spawns a helper. */
class FakeFrontmostApp : FrontmostApp {
    var starts = 0
        private set
    var stops = 0
        private set
    private var listener: ((FrontmostAppInfo) -> Unit)? = null
    private var last: FrontmostAppInfo? = null

    val watching: Boolean get() = listener != null

    override fun start(onChange: (FrontmostAppInfo) -> Unit) {
        starts++
        listener = onChange
    }

    override fun stop() {
        stops++
        listener = null
    }

    /** Reports [app] as frontmost (skipped when it is already the last one reported, as the helper does). */
    fun bringToFront(app: FrontmostAppInfo) {
        val current = listener ?: return
        if (app == last) return
        last = app
        current(app)
    }

    fun bringToFront(name: String, bundleId: String? = null) = bringToFront(FrontmostAppInfo(name, bundleId))
}
