package dev.youdroid.mobideck.desktop.app.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * The frame every screen of the companion window uses: a title row (with optional trailing
 * [actions]) above a scrolling column of readable width. Screens with their own layout (the deck
 * editor's grid) pass [scrollable] = false and fill the space themselves.
 */
@Composable
fun ScreenFrame(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    scrollable: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val spacing = DeckTheme.spacing
    Box(modifier.fillMaxSize().background(DeckTheme.colors.background), contentAlignment = Alignment.TopCenter) {
        val scroll = if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(
            Modifier
                .then(if (scrollable) Modifier.widthIn(max = DeckTheme.sizes.contentMaxWidth) else Modifier)
                .fillMaxWidth()
                .then(scroll)
                .padding(spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.lg),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
                Column(Modifier.weight(1f)) {
                    DeckText(title, style = DeckTheme.typography.title, modifier = Modifier.semantics { heading() })
                    subtitle?.let { DeckText(it, style = DeckTheme.typography.body, color = DeckTheme.colors.textSecondary, maxLines = 1) }
                }
                actions()
            }
            content()
        }
    }
}

/** The small round connection / state dot. */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(DeckTheme.sizes.statusDot).background(color, CircleShape))
}
