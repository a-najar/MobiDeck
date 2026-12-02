package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** One "press X to do Y" hint. A null [onClick] makes it informational only. */
@Immutable
data class DeckHint(val glyph: String, val label: String, val onClick: (() -> Unit)? = null)

/**
 * Bottom footer listing the controller actions available on this screen, right-aligned
 * ("Ⓐ Select   Ⓑ Back"). On touch devices each hint is also a tap target.
 */
@Composable
fun DeckHintBar(hints: List<DeckHint>, modifier: Modifier = Modifier) {
    val spacing = DeckTheme.spacing
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(DeckTheme.sizes.hintBarHeight)
            .background(DeckTheme.colors.surface)
            .padding(horizontal = spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(spacing.lg, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        hints.forEach { hint -> DeckHintItem(hint) }
    }
}

@Composable
private fun DeckHintItem(hint: DeckHint) {
    val shape = DeckTheme.shapes.medium
    val interaction = hint.onClick?.let { onClick ->
        Modifier
            .clickable(
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                role = Role.Button,
                onClick = onClick,
            )
    } ?: Modifier
    Row(
        modifier = Modifier
            .then(interaction)
            .defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget)
            .padding(horizontal = DeckTheme.spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeckGlyph(hint.glyph)
        DeckText(hint.label, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
    }
}

/**
 * Controller button glyph: a disc for face buttons ("A"), a pill for shoulders ("L1").
 * Optional [onClick] turns it into a ≥48dp touch target (used by [DeckTabs]).
 */
@Composable
fun DeckGlyph(glyph: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val colors = DeckTheme.colors
    val sizes = DeckTheme.sizes
    val pill = DeckTheme.shapes.pill
    val disc = @Composable {
        Box(
            Modifier
                .defaultMinSize(minWidth = sizes.glyph, minHeight = sizes.glyph)
                .background(colors.glyph, pill)
                .padding(horizontal = DeckTheme.spacing.xs),
            contentAlignment = Alignment.Center,
        ) {
            DeckText(glyph, style = DeckTheme.typography.sectionLabel, color = colors.onGlyph, textAlign = TextAlign.Center, maxLines = 1)
        }
    }
    if (onClick == null) {
        Box(modifier) { disc() }
    } else {
        Box(
            modifier
                .defaultMinSize(minWidth = sizes.minTouchTarget, minHeight = sizes.minTouchTarget)
                .clickable(
                    interactionSource = null,
                    indication = rememberDeckIndication(pill),
                    role = Role.Button,
                    onClickLabel = glyph,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) { disc() }
    }
}
