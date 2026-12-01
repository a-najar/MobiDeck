package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * Edge-to-edge screen frame: [topBar] / content / [bottomBar] on the background colour.
 * Bars paint behind the system bars and pad their content by the safe-drawing insets, so
 * nothing is hidden under the status bar, navigation bar or a display cutout.
 */
@Composable
fun DeckScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val insets = WindowInsets.safeDrawing
    Column(
        modifier
            .fillMaxSize()
            .background(DeckTheme.colors.background),
    ) {
        Box(Modifier.background(DeckTheme.colors.surface).windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            topBar()
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal)),
        ) {
            ProvideDeckContent(DeckTheme.colors.textPrimary) { content() }
        }
        Box(Modifier.background(DeckTheme.colors.surface).windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
            bottomBar()
        }
    }
}

/** Screen title on the left, actions ([DeckIconButton]s) on the right. */
@Composable
fun DeckTopBar(
    title: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(DeckTheme.sizes.topBarHeight)
            .padding(start = DeckTheme.spacing.lg, end = DeckTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs),
    ) {
        DeckText(
            text = title,
            style = DeckTheme.typography.title,
            maxLines = 1,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        actions()
    }
}
