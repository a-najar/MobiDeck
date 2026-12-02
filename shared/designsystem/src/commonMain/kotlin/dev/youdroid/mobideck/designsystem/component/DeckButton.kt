package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckColors
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** Visual weight of a [DeckButton]. One Primary per screen region; the rest Secondary/Ghost. */
enum class DeckButtonVariant { Primary, Secondary, Ghost, Danger }

@Immutable
private data class DeckButtonColors(val container: Brush, val content: Color)

private fun DeckColors.buttonColors(variant: DeckButtonVariant): DeckButtonColors = when (variant) {
    // Horizontal gradient: the signature "lit" primary action of handheld-console UIs.
    DeckButtonVariant.Primary -> DeckButtonColors(Brush.horizontalGradient(listOf(accent, accentDeep)), onAccent)
    DeckButtonVariant.Secondary -> DeckButtonColors(SolidColor(surfaceHigh), textPrimary)
    DeckButtonVariant.Ghost -> DeckButtonColors(SolidColor(Color.Transparent), textPrimary)
    DeckButtonVariant.Danger -> DeckButtonColors(SolidColor(danger), onDanger)
}

@Composable
fun DeckButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: DeckButtonVariant = DeckButtonVariant.Primary,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val shape = DeckTheme.shapes.medium
    val spacing = DeckTheme.spacing
    val colors = DeckTheme.colors.buttonColors(variant)
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget)
            .alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha)
            .background(colors.container, shape)
            .clickable(
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = spacing.xl, vertical = spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProvideDeckContent(colors.content, DeckTheme.typography.label) {
            if (leadingIcon != null) {
                DeckIcon(leadingIcon, contentDescription = null, size = DeckTheme.sizes.iconSmall)
            }
            DeckText(text, maxLines = 1)
        }
    }
}

/**
 * Square icon-only button (top bar actions). [contentDescription] is required: there is no label.
 * It is set on the clickable node itself (the icon is decorative), so VoiceOver and TalkBack announce
 * it as the button's name rather than relying on merging a child image's description (F22).
 */
@Composable
fun DeckIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = DeckTheme.shapes.medium
    Box(
        modifier = modifier
            .size(DeckTheme.sizes.minTouchTarget)
            .alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha)
            .clickable(
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        DeckIcon(icon, contentDescription = null)
    }
}
