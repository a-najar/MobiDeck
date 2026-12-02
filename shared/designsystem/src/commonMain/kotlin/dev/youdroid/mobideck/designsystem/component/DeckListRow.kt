package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * A settings-style row: optional icon, title + optional subtitle, trailing slot.
 * The whole row is the touch/focus target when [onClick] is set.
 */
@Composable
fun DeckListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val shape = DeckTheme.shapes.medium
    val interaction = if (onClick != null) {
        Modifier
            .clickable(interactionSource = null, indication = rememberDeckIndication(shape), onClick = onClick)
    } else {
        Modifier
    }
    DeckRowLayout(title, subtitle, leadingIcon, modifier.then(interaction), trailing)
}

/** A row whose entire area toggles [checked] — one focus stop, announced as a switch. */
@Composable
fun DeckToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val shape = DeckTheme.shapes.medium
    DeckRowLayout(
        title = title,
        subtitle = subtitle,
        leadingIcon = leadingIcon,
        modifier = modifier
            .alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha)
            .toggleable(
                value = checked,
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    ) {
        DeckToggle(checked = checked, onCheckedChange = null)
    }
}

/** Uppercase, letter-spaced label that starts a group of rows or tiles. */
@Composable
fun DeckSectionHeader(text: String, modifier: Modifier = Modifier) {
    DeckText(
        text = text.uppercase(),
        style = DeckTheme.typography.sectionLabel,
        color = DeckTheme.colors.textMuted,
        modifier = modifier
            .semantics { heading() }
            .padding(vertical = DeckTheme.spacing.sm),
    )
}

@Composable
private fun DeckRowLayout(
    title: String,
    subtitle: String?,
    leadingIcon: ImageVector?,
    modifier: Modifier,
    trailing: @Composable RowScope.() -> Unit,
) {
    val spacing = DeckTheme.spacing
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget + spacing.sm)
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(spacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            DeckIcon(leadingIcon, contentDescription = null, tint = DeckTheme.colors.textSecondary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.xxs)) {
            DeckText(title, style = DeckTheme.typography.label, maxLines = 1)
            if (subtitle != null) {
                DeckText(subtitle, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary, maxLines = 2)
            }
        }
        trailing()
    }
}
