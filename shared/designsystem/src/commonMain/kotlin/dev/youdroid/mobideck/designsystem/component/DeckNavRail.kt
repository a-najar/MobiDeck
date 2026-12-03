package dev.youdroid.mobideck.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** One destination of a [DeckNavRail]. */
data class DeckNavItem(val label: String, val icon: ImageVector)

/**
 * A vertical section rail for pointer-first windows (the desktop companion): icon above label, the
 * current item on a raised surface with an accent bar. Each item is one focus stop announced as a
 * tab; [header] / [footer] sit above / below the items. Additive: no phone screen uses it.
 */
@Composable
fun DeckNavRail(
    items: List<DeckNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable ColumnScope.() -> Unit = {},
    footer: @Composable ColumnScope.() -> Unit = {},
) {
    val spacing = DeckTheme.spacing
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(DeckTheme.sizes.navRail)
            .background(DeckTheme.colors.surface)
            .padding(vertical = spacing.md, horizontal = spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        header()
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            items.forEachIndexed { index, item ->
                DeckNavRailItem(item, selected = index == selectedIndex, onClick = { onSelect(index) })
            }
        }
        Box(Modifier.weight(1f))
        footer()
    }
}

@Composable
private fun DeckNavRailItem(item: DeckNavItem, selected: Boolean, onClick: () -> Unit) {
    val colors = DeckTheme.colors
    val shape = DeckTheme.shapes.medium
    val duration = DeckTheme.motion.standardDurationMs
    val content by animateColorAsState(if (selected) colors.textPrimary else colors.textSecondary, tween(duration), label = "railContent")
    val fill by animateColorAsState(if (selected) colors.surfaceRaised else Color.Transparent, tween(duration), label = "railFill")
    val bar by animateColorAsState(if (selected) colors.accent else Color.Transparent, tween(duration), label = "railBar")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget)
            .background(fill, shape)
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                role = Role.Tab,
                onClick = onClick,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(DeckTheme.sizes.navIndicator).height(DeckTheme.sizes.icon).background(bar, DeckTheme.shapes.small))
        Column(
            Modifier.weight(1f).padding(vertical = DeckTheme.spacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xxs),
        ) {
            // Decorative: the label below names the item for screen readers.
            DeckIcon(item.icon, contentDescription = null, tint = content)
            DeckText(item.label, style = DeckTheme.typography.caption, color = content, maxLines = 1, textAlign = TextAlign.Center)
        }
        Box(Modifier.width(DeckTheme.sizes.navIndicator))
    }
}
