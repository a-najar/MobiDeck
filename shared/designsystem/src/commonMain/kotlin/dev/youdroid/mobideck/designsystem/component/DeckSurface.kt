package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * A layer of the UI: background colour + shape + the content colour that goes with it.
 * Use the colour roles in order of depth: background → surface → surfaceRaised → surfaceHigh.
 */
@Composable
fun DeckSurface(
    modifier: Modifier = Modifier,
    shape: Shape = DeckTheme.shapes.large,
    color: Color = DeckTheme.colors.surface,
    contentColor: Color = DeckTheme.colors.textPrimary,
    border: BorderStroke? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val borderModifier = if (border != null) Modifier.border(border, shape) else Modifier
    Box(
        modifier
            .clip(shape)
            .background(color, shape)
            .then(borderModifier),
    ) {
        ProvideDeckContent(contentColor) { content() }
    }
}

/** 1dp hairline between rows. */
@Composable
fun DeckDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(DeckTheme.sizes.divider)
            .background(DeckTheme.colors.divider),
    )
}
