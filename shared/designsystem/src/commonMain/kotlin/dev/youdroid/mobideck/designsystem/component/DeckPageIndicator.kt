package dev.youdroid.mobideck.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * Page dots: the current page is a stretched accent pill, the rest are small muted dots.
 * Purely visual, announced as "Page n of m"; navigation lives on the surrounding buttons
 * and the swipe gesture.
 */
@Composable
fun DeckPageIndicator(
    pageCount: Int,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    orientation: Orientation = Orientation.Horizontal,
) {
    val spacing = DeckTheme.spacing.xs
    val description = "Page ${selectedIndex + 1} of $pageCount"
    val semantics = modifier.clearAndSetSemantics { stateDescription = description }
    val dots: @Composable () -> Unit = {
        repeat(pageCount) { index -> PageDot(selected = index == selectedIndex, orientation = orientation) }
    }
    if (orientation == Orientation.Horizontal) {
        Row(semantics, horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.CenterVertically) { dots() }
    } else {
        Column(semantics, verticalArrangement = Arrangement.spacedBy(spacing), horizontalAlignment = Alignment.CenterHorizontally) { dots() }
    }
}

@Composable
private fun PageDot(selected: Boolean, orientation: Orientation) {
    val sizes = DeckTheme.sizes
    val motion = DeckTheme.motion
    val length by animateDpAsState(if (selected) sizes.pageDotSelected else sizes.pageDot, tween(motion.focusDurationMs), label = "dotLength")
    val color by animateColorAsState(
        if (selected) DeckTheme.colors.accent else DeckTheme.colors.textMuted,
        tween(motion.focusDurationMs),
        label = "dotColor",
    )
    val dotSize = if (orientation == Orientation.Horizontal) Modifier.size(length, sizes.pageDot) else Modifier.size(sizes.pageDot, length)
    Box(dotSize.background(color, DeckTheme.shapes.pill))
}
