package dev.youdroid.mobideck.domain.remote

/**
 * The Touch Bar–style strip the desktop sends (PROTOCOL.md v1.2): a fixed Esc, an app region
 * that follows the computer's frontmost app, and a control strip of system sliders/buttons.
 * Every item comes from the desktop; the phone only sends ids back.
 */
data class TouchStrip(
    val app: StripApp?,
    val escape: StripItem.Button?,
    val items: List<StripItem>,
    val controls: List<StripItem>,
    val functionKeys: Boolean,
) {
    /** Every image hash the strip shows, so the image sync can fetch them like key pictures. */
    val imageHashes: Set<String>
        get() = buildSet {
            app?.imageHash?.let(::add)
            escape?.imageHash?.let(::add)
            (items + controls).forEach { item ->
                item.imageHash?.let(::add)
                if (item is StripItem.Scrubber) item.entries.forEach { entry -> entry.imageHash?.let(::add) }
            }
        }

    fun withSliderValue(id: String, value: Float): TouchStrip {
        fun List<StripItem>.update() = map { if (it is StripItem.Slider && it.id == id) it.copy(value = value) else it }
        return copy(items = items.update(), controls = controls.update())
    }

    companion object {
        /** `fn` row ids defined by the protocol: fn:f1 … fn:f12. */
        val FUNCTION_KEY_IDS: List<String> = (1..12).map { "fn:f$it" }
    }
}

/** The computer's frontmost app, shown as a small icon at the start of the app region. */
data class StripApp(val name: String, val imageHash: String?)

sealed interface StripItem {
    val id: String
    val label: String
    val glyph: String?
    val imageHash: String?
    /** v1.3 named icon (PROTOCOL.md), drawn by the app; preferred over [glyph]. */
    val iconName: String?

    data class Button(
        override val id: String,
        override val label: String,
        override val glyph: String?,
        override val imageHash: String?,
        override val iconName: String?,
        val backgroundRgb: Int?,
    ) : StripItem

    /** [value] and [step] are in 0..1; [step] is the computer's granularity (e.g. 1/16 for volume). */
    data class Slider(
        override val id: String,
        override val label: String,
        override val glyph: String?,
        override val imageHash: String?,
        override val iconName: String?,
        val value: Float,
        val step: Float,
    ) : StripItem

    /** A horizontally scrolling row of small choices (emoji, tabs…); tapping one presses its id. */
    data class Scrubber(
        override val id: String,
        override val label: String,
        override val glyph: String?,
        override val imageHash: String?,
        override val iconName: String?,
        val entries: List<Button>,
    ) : StripItem
}

/** Where the phone shows the touch strip relative to the keys. A phone-side preference. */
enum class StripPosition { Bottom, Top, Hidden }

/** How hard the phone "clicks" under your finger. [intensity] is 0..1 for the vibrator. */
enum class HapticStrength(val intensity: Float) { Off(0f), Light(0.45f), Medium(0.75f), Strong(1f) }
