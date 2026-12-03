package dev.youdroid.mobideck.desktop.server.strip

/**
 * v1.2 system sliders (volume, brightness) behind one port. Port of `LevelsSource` +
 * `SliderBackend` in desktop-companion/src/strip/levels.ts.
 *
 * Contract (as in the reference):
 * - [start] starts the long-running monitor (one helper process, a JSON line whenever a level
 *   changes); [onReading] gets each changed reading. [stop] ends it. Both are idempotent.
 * - [sliders] are the sliders this computer offers; one with [SliderSpec.needsReading] is offered
 *   only once a reading for it arrived.
 * - [apply] sets [target] (already clamped to 0..1 and rate limited by the session) and returns the
 *   value to echo in `sliderValue` (authoritative, or the best estimate for a relative backend).
 * - Scripts are constants; values travel as environment variables (MD_VALUE / MD_STEPS), never
 *   spliced into a script. A dry run (`fakes.RecordingLevelControl`, or the real one with dry run
 *   on) only logs what it would set.
 */
interface LevelControl {
    val sliders: List<SliderSpec>

    fun start(onReading: (LevelsReading) -> Unit)

    fun stop()

    suspend fun apply(id: SliderId, target: Double, current: Double): Double
}

enum class SliderId(val wire: String) {
    Brightness("brightness"),
    Volume("volume"),
    ;

    companion object {
        fun fromWire(value: String): SliderId? = entries.firstOrNull { it.wire == value }
    }
}

data class SliderSpec(
    val id: SliderId,
    /** Granularity in 0..1 units (sent as the slider's `step`). */
    val step: Double,
    /** Relative only (key codes): [LevelControl.apply] turns the change since `current` into steps. */
    val relative: Boolean = false,
    /** Offer the slider only once the monitor produced a reading (Windows brightness: laptops only). */
    val needsReading: Boolean = false,
)

/** Levels in 0..1 by slider; a missing entry = not known (yet). */
typealias LevelsReading = Map<SliderId, Double>

/** Stand-in for computers without level control: no sliders, nothing watched. */
object NoLevelControl : LevelControl {
    override val sliders: List<SliderSpec> = emptyList()

    override fun start(onReading: (LevelsReading) -> Unit) = Unit

    override fun stop() = Unit

    override suspend fun apply(id: SliderId, target: Double, current: Double): Double = current
}
