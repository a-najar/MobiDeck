package dev.youdroid.mobideck.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * Top tab strip with shoulder-button hints ("L1" / "R1") at each end — the console way of
 * saying "you can page through these". The hints are tappable on touch devices and step the
 * selection left/right. Pass null for both glyphs where there is no gamepad (the desktop companion).
 */
@Composable
fun DeckTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    previousGlyph: String? = "L1",
    nextGlyph: String? = "R1",
) {
    val spacing = DeckTheme.spacing
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = spacing.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        previousGlyph?.let { DeckGlyph(it, onClick = { if (selectedIndex > 0) onSelect(selectedIndex - 1) }) }
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            tabs.forEachIndexed { index, label ->
                DeckTab(label = label, selected = index == selectedIndex, onClick = { onSelect(index) })
            }
        }
        nextGlyph?.let { DeckGlyph(it, onClick = { if (selectedIndex < tabs.lastIndex) onSelect(selectedIndex + 1) }) }
    }
}

@Composable
private fun DeckTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = DeckTheme.colors
    val shape = DeckTheme.shapes.medium
    val duration = DeckTheme.motion.standardDurationMs
    val textColor by animateColorAsState(if (selected) colors.textPrimary else colors.textMuted, tween(duration), label = "tabText")
    val underline by animateColorAsState(if (selected) colors.accent else Color.Transparent, tween(duration), label = "tabUnderline")
    Column(
        modifier = Modifier
            .defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget)
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = DeckTheme.spacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DeckText(label, style = DeckTheme.typography.label, color = textColor, maxLines = 1)
        Box(
            Modifier
                .padding(top = DeckTheme.spacing.xs)
                .fillMaxWidth()
                .height(DeckTheme.sizes.focusRingWidth)
                .background(underline, DeckTheme.shapes.small),
        )
    }
}
