package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * The live-state layer of a [DeckKey] (PROTOCOL v1.4 `keyState`), drawn over the key face:
 * - a level [gauge] (0..1) as a thin bar along the bottom edge (accent fill on a divider track),
 * - a [badge] count in a small pill at the top end,
 * - an accent LED at the top start while [lit] (an "on" toggle).
 *
 * Sizes follow the key's shorter side, like the rest of the key face.
 */
@Composable
internal fun BoxScope.DeckKeyStateDecor(gauge: Float?, badge: String?, lit: Boolean) {
    if (gauge == null && badge == null && !lit) return
    BoxWithConstraints(Modifier.matchParentSize()) {
        val side = min(maxWidth, maxHeight)
        val spacing = DeckTheme.spacing
        val colors = DeckTheme.colors
        if (gauge != null) {
            val level = gauge.coerceIn(0f, 1f)
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = spacing.md, end = spacing.md, bottom = spacing.xs)
                    .fillMaxWidth()
                    .height(DeckTheme.sizes.keyAccentBar)
                    .background(colors.divider, DeckTheme.shapes.pill),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(level)
                        .height(DeckTheme.sizes.keyAccentBar)
                        .background(colors.accent, DeckTheme.shapes.pill),
                )
            }
        }
        if (lit) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(spacing.sm)
                    .size(side * LED_RATIO)
                    .background(colors.accent, DeckTheme.shapes.pill),
            )
        }
        if (badge != null) {
            val fontSize = with(LocalDensity.current) { (side * BADGE_TEXT_RATIO).toSp().value }.coerceIn(MIN_BADGE_SP, MAX_BADGE_SP).sp
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(spacing.xs)
                    .widthIn(min = side * BADGE_MIN_RATIO)
                    .background(colors.accentDeep, DeckTheme.shapes.pill)
                    .padding(horizontal = spacing.xs),
                contentAlignment = Alignment.Center,
            ) {
                DeckText(
                    badge,
                    style = DeckTheme.typography.label.copy(fontSize = fontSize, lineHeight = fontSize * BADGE_LINE_HEIGHT),
                    color = colors.onAccent,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

private const val LED_RATIO = 0.07f
private const val BADGE_TEXT_RATIO = 0.11f
private const val BADGE_MIN_RATIO = 0.18f
private const val BADGE_LINE_HEIGHT = 1.3f
private const val MIN_BADGE_SP = 9f
private const val MAX_BADGE_SP = 16f
