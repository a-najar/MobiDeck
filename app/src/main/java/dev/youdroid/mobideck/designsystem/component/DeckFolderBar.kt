package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * The bar over an open folder on the deck: a back button (always there, so a folder page is never a
 * dead end) and a breadcrumb of where the folder lives ("Main › Tools › Git"), the innermost
 * folder in the primary colour. [path] is outermost first.
 */
@Composable
fun DeckFolderBar(
    path: List<String>,
    backDescription: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = DeckTheme.spacing
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = DeckTheme.sizes.minTouchTarget)
            .background(DeckTheme.colors.surface, DeckTheme.shapes.medium)
            .padding(end = spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        // ChevronRight turned around: the deck's one chevron, so the arrows all match.
        DeckIconButton(DeckIcons.ChevronRight, backDescription, onClick = onBack, modifier = Modifier.rotate(BACK_ROTATION))
        deckSymbol(FOLDER_ICON)?.let { DeckIcon(it, contentDescription = null, tint = DeckTheme.colors.accent, size = DeckTheme.sizes.iconSmall) }
        BasicText(
            breadcrumb(path),
            Modifier.weight(1f).semantics { heading() },
            style = DeckTheme.typography.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun breadcrumb(path: List<String>): AnnotatedString {
    val muted = SpanStyle(color = DeckTheme.colors.textSecondary)
    val current = SpanStyle(color = DeckTheme.colors.textPrimary)
    return buildAnnotatedString {
        path.forEachIndexed { index, name ->
            val last = index == path.lastIndex
            withStyle(if (last) current else muted) { append(name) }
            if (!last) withStyle(muted) { append(SEPARATOR) }
        }
    }
}

private const val BACK_ROTATION = 180f
private const val FOLDER_ICON = "folder-open"
private const val SEPARATOR = "  ›  "
