package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * Thin determinate progress bar: an `accent` fill on a `divider` track, pill-shaped. Announced
 * to screen readers as a progress value. [progress] is clamped to 0..1.
 */
@Composable
fun DeckProgressBar(progress: Float, modifier: Modifier = Modifier) {
    val value = progress.coerceIn(0f, 1f)
    val shape = DeckTheme.shapes.pill
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(DeckTheme.sizes.progressBar)
            .background(DeckTheme.colors.divider, shape)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f) },
    ) {
        Box(Modifier.width(maxWidth * value).height(DeckTheme.sizes.progressBar).background(DeckTheme.colors.accent, shape))
    }
}
