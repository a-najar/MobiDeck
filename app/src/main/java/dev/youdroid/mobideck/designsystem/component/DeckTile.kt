package dev.youdroid.mobideck.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * Portrait "capsule" tile for a library/shelf row. When focused (D-pad) or hovered it grows
 * by [dev.youdroid.mobideck.designsystem.theme.DeckMotion.focusScale] and shows the focus
 * ring — the core handheld-console navigation cue. Label and caption sit under the art.
 *
 * Give the row that holds tiles enough vertical padding that the scaled tile and its glow
 * are not clipped.
 */
@Composable
fun DeckTile(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    art: @Composable BoxScope.() -> Unit,
) {
    val shape = DeckTheme.shapes.large
    val motion = DeckTheme.motion
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val hovered by interactionSource.collectIsHoveredAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused || hovered) motion.focusScale else 1f,
        animationSpec = tween(motion.focusDurationMs),
        label = "tileScale",
    )

    Column(
        modifier = modifier.width(DeckTheme.sizes.tileWidth),
        verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(DeckTheme.sizes.tileArtHeight)
                // Scale is read in the draw phase so focus animation never recomposes.
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                // Not clipped: the focus ring/glow is drawn on the shape edge and must stay whole.
                .clickable(
                    interactionSource = interactionSource,
                    indication = rememberDeckIndication(shape),
                    role = Role.Button,
                    onClickLabel = title,
                    onClick = onClick,
                ),
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .clip(shape)
                    .background(DeckTheme.colors.surfaceRaised, shape),
                content = art,
            )
        }
        DeckText(title, style = DeckTheme.typography.label, maxLines = 1)
        if (caption != null) {
            DeckText(caption, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary, maxLines = 1)
        }
    }
}
