package dev.youdroid.mobideck.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 4dp-based spacing scale. Use these for padding / gaps; never inline `dp` in screens. */
@Immutable
data class DeckSpacing(
    val xxs: Dp = 2.dp,
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp,
)

/** Fixed component sizes that several components must agree on. */
@Immutable
data class DeckSizes(
    /** Minimum touch target for anything interactive. */
    val minTouchTarget: Dp = 48.dp,
    val icon: Dp = 24.dp,
    val iconSmall: Dp = 18.dp,
    val focusRingWidth: Dp = 2.dp,
    val topBarHeight: Dp = 56.dp,
    val hintBarHeight: Dp = 48.dp,
    val glyph: Dp = 22.dp,
    val toggleTrackWidth: Dp = 44.dp,
    val toggleTrackHeight: Dp = 24.dp,
    val toggleThumb: Dp = 18.dp,
    val tileWidth: Dp = 132.dp,
    val tileArtHeight: Dp = 176.dp,
    val divider: Dp = 1.dp,
    val spinner: Dp = 32.dp,
    val spinnerStroke: Dp = 3.dp,
    val codeCell: Dp = 48.dp,
    /** Outline that flashes on a remote key after the desktop answers a press. */
    val keyFeedbackStroke: Dp = 3.dp,
    /** The thin bar that shows a key's user colour (PROTOCOL v1.3 calm colours) instead of a fill. */
    val keyAccentBar: Dp = 3.dp,
    /** Upper bound (height) so keys stay key-sized on tablets; phones are limited by the screen. */
    val keyMax: Dp = 240.dp,
    /** The deck's side rail (landscape) / bottom bar (portrait): disconnect, status, pages. */
    val deckRail: Dp = 64.dp,
    val pageDot: Dp = 6.dp,
    /** The selected page dot stretches along the indicator. */
    val pageDotSelected: Dp = 18.dp,
    val statusDot: Dp = 10.dp,
    /** Determinate progress (relayed transfers). */
    val progressBar: Dp = 4.dp,
    /** The Touch Bar–style strip under the keys. */
    val touchStrip: Dp = 60.dp,
    /** Below this width (a portrait phone) the touch strip stacks into two rows: app buttons, then controls. */
    val stripStackBelow: Dp = 600.dp,
    val stripButtonMinWidth: Dp = 64.dp,
    val stripIcon: Dp = 28.dp,
    val sliderTrack: Dp = 6.dp,
    val sliderThumb: Dp = 22.dp,
    /** Expanded (full-screen) Touch Bar. */
    val expandedButton: Dp = 88.dp,
    val expandedButtonWidth: Dp = 112.dp,
    val expandedIcon: Dp = 32.dp,
    val expandedAppIcon: Dp = 36.dp,
    val expandedSlider: Dp = 64.dp,
    val expandedSliderLabel: Dp = 104.dp,
    /** Finger travel for 0→100 % in the strip's press-and-hold quick-adjust gesture. */
    val quickSlideRange: Dp = 200.dp,
    /** Icon review swatches (catalog / previews): cell width fits the longest symbol name. */
    val swatchCell: Dp = 112.dp,
    val swatchIcon: Dp = 40.dp,
    /** Readable line length for forms and messages on tablets / landscape. */
    val contentMaxWidth: Dp = 560.dp,
    /** Desktop companion: width of the section rail (icon + label items). */
    val navRail: Dp = 88.dp,
    /** Desktop companion: the selection bar beside the current rail item. */
    val navIndicator: Dp = 3.dp,
    /** Desktop companion: the deck editor's key inspector beside the grid. */
    val inspectorPanel: Dp = 272.dp,
    /** Desktop companion: width of an in-window dialog (prompt, icon chooser, picker). */
    val dialogWidth: Dp = 440.dp,
    /** Desktop companion: a panel docked beside the deck editor (action picker, steps editor); it takes the inspector's place. */
    val sidePanel: Dp = 360.dp,
)

/** Motion tokens. Focus feedback is fast — navigation by D-pad must feel instantaneous. */
@Immutable
data class DeckMotion(
    val focusDurationMs: Int = 120,
    val standardDurationMs: Int = 200,
    /** How much a tile grows when focused or hovered. */
    val focusScale: Float = 1.06f,
    /** How far a remote key sinks while held — mimics a physical key travel. */
    val pressScale: Float = 0.93f,
    /** Content alpha for disabled controls. */
    val disabledAlpha: Float = 0.38f,
    /** Press/release spring: a little overshoot on release reads as a physical key popping back. */
    val pressSpringDamping: Float = 0.5f,
    val pressSpringStiffness: Float = 900f,
    /** Content swaps (strip context, expand/collapse, fn) — long enough to follow, short enough to not wait on. */
    val contentDurationMs: Int = 240,
    /** How far a swiped-away deck page shrinks and dims. */
    val pageAwayScale: Float = 0.92f,
    val pageAwayAlpha: Float = 0.4f,
    /** Strip buttons sink less than keys: they're smaller. */
    val stripPressScale: Float = 0.9f,
)
