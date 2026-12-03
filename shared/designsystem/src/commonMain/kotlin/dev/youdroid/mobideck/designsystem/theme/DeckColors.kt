package dev.youdroid.mobideck.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Semantic colour roles for MobiDeck. Screens and components read these through
 * [DeckTheme.colors] — never a raw palette value.
 *
 * Handheld-console look: near-black blue-slate layers that step up in lightness as they
 * get "closer" to the user, one saturated blue accent, and focus shown as a bright ring
 * plus an accent glow (so D-pad / keyboard navigation is always obvious).
 */
@Immutable
data class DeckColors(
    /** Window background, the deepest layer. */
    val background: Color,
    /** Panels, top bar, hint bar. */
    val surface: Color,
    /** Cards, list rows and tiles sitting on a surface. */
    val surfaceRaised: Color,
    /** Secondary buttons, toggle tracks (off), selected rows. */
    val surfaceHigh: Color,
    val accent: Color,
    /** Darker end of the primary-button gradient. */
    val accentDeep: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    /** Captions and section labels. Only guaranteed legible on [background] and [surface]. */
    val textMuted: Color,
    val divider: Color,
    val focusRing: Color,
    val focusGlow: Color,
    val pressOverlay: Color,
    val hoverOverlay: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val onDanger: Color,
    /** Button-hint glyph disc (the "A" / "B" circles in the hint bar). */
    val glyph: Color,
    val onGlyph: Color,
    /** The touch strip: true black like the Touch Bar's OLED, so it reads as a separate surface. */
    val strip: Color,
    /** Buttons on the strip. */
    val stripButton: Color,
    /** Desktop companion: dims the window behind an in-window dialog. */
    val scrim: Color = Color.Unspecified,
    /** Desktop companion: true black behind live video (the Webcam window's letterbox bars). */
    val video: Color = Color.Unspecified,
) {
    companion object {
        /** The only scheme. The console aesthetic is dark-by-design; see the deck-design-system skill. */
        val Dark = DeckColors(
            background = DeckPalette.Slate950,
            surface = DeckPalette.Slate900,
            surfaceRaised = DeckPalette.Slate800,
            surfaceHigh = DeckPalette.Slate700,
            accent = DeckPalette.Blue500,
            accentDeep = DeckPalette.Blue700,
            onAccent = DeckPalette.White,
            textPrimary = DeckPalette.White,
            textSecondary = DeckPalette.Grey300,
            textMuted = DeckPalette.Grey500,
            divider = DeckPalette.White.copy(alpha = 0.08f),
            focusRing = DeckPalette.White,
            focusGlow = DeckPalette.Blue500.copy(alpha = 0.55f),
            pressOverlay = DeckPalette.Black.copy(alpha = 0.22f),
            hoverOverlay = DeckPalette.White.copy(alpha = 0.06f),
            success = DeckPalette.Green400,
            warning = DeckPalette.Amber400,
            danger = DeckPalette.Red600,
            onDanger = DeckPalette.White,
            glyph = DeckPalette.Grey300,
            onGlyph = DeckPalette.Slate950,
            strip = DeckPalette.Black,
            stripButton = DeckPalette.Slate800,
            scrim = DeckPalette.Black.copy(alpha = 0.6f),
            video = DeckPalette.Black,
        )
    }
}

/** Raw palette. Private to the theme package on purpose: UI code uses [DeckColors] roles. */
internal object DeckPalette {
    val Black = Color(0xFF000000)
    val White = Color(0xFFFFFFFF)

    val Slate950 = Color(0xFF0B0E13)
    val Slate900 = Color(0xFF14181F)
    val Slate800 = Color(0xFF1D222B)
    val Slate700 = Color(0xFF2C323D)

    val Grey300 = Color(0xFFC4C9CE)
    val Grey500 = Color(0xFF8A929B)

    val Blue500 = Color(0xFF1A93EE) // not brighter: white labels need ≥3:1 (see DeckColorsContrastTest)
    val Blue700 = Color(0xFF0A6FD1)

    val Green400 = Color(0xFF59BF40)
    val Amber400 = Color(0xFFF2B33D)
    val Red600 = Color(0xFFC9303A)
}
