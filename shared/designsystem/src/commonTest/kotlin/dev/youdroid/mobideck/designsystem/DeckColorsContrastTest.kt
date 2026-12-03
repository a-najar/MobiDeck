package dev.youdroid.mobideck.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.youdroid.mobideck.designsystem.theme.DeckColors
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guards the colour roles against WCAG AA regressions. If a token change fails here, fix the
 * token — don't lower the threshold.
 */
class DeckColorsContrastTest {

    private val colors = DeckColors.Dark
    private val allSurfaces = mapOf(
        "background" to colors.background,
        "surface" to colors.surface,
        "surfaceRaised" to colors.surfaceRaised,
        "surfaceHigh" to colors.surfaceHigh,
        "strip" to colors.strip,
        "stripButton" to colors.stripButton,
        "video" to colors.video,
    )

    @Test
    fun `primary and secondary text meet AA on every surface`() {
        allSurfaces.forEach { (name, surface) ->
            assertContrast("textPrimary on $name", colors.textPrimary, surface, AA_BODY)
            assertContrast("textSecondary on $name", colors.textSecondary, surface, AA_BODY)
        }
    }

    @Test
    fun `muted text meets AA on background and surface`() {
        assertContrast("textMuted on background", colors.textMuted, colors.background, AA_BODY)
        assertContrast("textMuted on surface", colors.textMuted, colors.surface, AA_BODY)
    }

    @Test
    fun `button labels meet AA on their containers`() {
        // Primary is a gradient: the lightest edge must still reach 3:1, the deep end full AA.
        assertContrast("onAccent on accent", colors.onAccent, colors.accent, AA_LARGE)
        assertContrast("onAccent on accentDeep", colors.onAccent, colors.accentDeep, AA_BODY)
        assertContrast("onDanger on danger", colors.onDanger, colors.danger, AA_BODY)
        assertContrast("onGlyph on glyph", colors.onGlyph, colors.glyph, AA_BODY)
    }

    @Test
    fun `focus ring is clearly visible against every surface`() {
        allSurfaces.forEach { (name, surface) ->
            assertContrast("focusRing on $name", colors.focusRing, surface, NON_TEXT_UI)
        }
    }

    private fun assertContrast(label: String, foreground: Color, background: Color, minimum: Double) {
        val ratio = contrast(foreground.compositeOver(background), background)
        assertTrue(ratio >= minimum, "$label contrast is ${kotlin.math.round(ratio * 100) / 100}, needs ≥ $minimum")
    }

    private fun contrast(a: Color, b: Color): Double {
        val lighter = maxOf(a.luminance(), b.luminance()) + 0.05
        val darker = minOf(a.luminance(), b.luminance()) + 0.05
        return lighter / darker
    }

    private companion object {
        const val AA_BODY = 4.5
        const val AA_LARGE = 3.0
        const val NON_TEXT_UI = 3.0
    }
}
