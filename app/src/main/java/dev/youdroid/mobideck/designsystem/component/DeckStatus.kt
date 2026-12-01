package dev.youdroid.mobideck.designsystem.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** Indeterminate progress: a rotating accent arc. */
@Composable
fun DeckSpinner(
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = DeckTheme.sizes.spinner,
) {
    val color = DeckTheme.colors.accent
    val stroke = DeckTheme.sizes.spinnerStroke
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = FULL_TURN,
        animationSpec = infiniteRepeatable(tween(SPIN_DURATION_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "spinnerAngle",
    )
    Canvas(modifier.size(size).semantics { this.contentDescription = contentDescription }) {
        rotate(angle) {
            drawArc(color, startAngle = 0f, sweepAngle = ARC_SWEEP, useCenter = false, style = Stroke(stroke.toPx(), cap = StrokeCap.Round))
        }
    }
}

enum class DeckBannerTone { Info, Success, Warning, Error }

/**
 * Inline status message with a coloured edge. Announced politely to screen readers.
 * Optional trailing [action] (usually a Ghost [DeckButton]).
 */
@Composable
fun DeckBanner(
    message: String,
    modifier: Modifier = Modifier,
    tone: DeckBannerTone = DeckBannerTone.Info,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = DeckTheme.colors
    val edge = when (tone) {
        DeckBannerTone.Info -> colors.accent
        DeckBannerTone.Success -> colors.success
        DeckBannerTone.Warning -> colors.warning
        DeckBannerTone.Error -> colors.danger
    }
    DeckSurface(modifier = modifier.fillMaxWidth(), color = colors.surfaceRaised, shape = DeckTheme.shapes.medium) {
        Row(
            Modifier.height(IntrinsicSize.Min).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md),
        ) {
            Box(Modifier.width(DeckTheme.spacing.xs).fillMaxHeight().background(edge))
            DeckText(
                message,
                style = DeckTheme.typography.body,
                modifier = Modifier.weight(1f).padding(vertical = DeckTheme.spacing.md),
            )
            if (action != null) action()
        }
    }
}

private const val FULL_TURN = 360f
private const val ARC_SWEEP = 270f
private const val SPIN_DURATION_MS = 900
