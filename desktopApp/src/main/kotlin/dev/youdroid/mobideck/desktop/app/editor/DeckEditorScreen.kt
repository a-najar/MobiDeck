package dev.youdroid.mobideck.desktop.app.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckKey
import dev.youdroid.mobideck.designsystem.component.DeckKeyPlaceholder
import dev.youdroid.mobideck.designsystem.component.DeckSpinner
import dev.youdroid.mobideck.designsystem.component.DeckTabs
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame

/** Intents of [DeckEditorScreen], bound to [DeckEditorViewModel]. */
class DeckEditorActions(
    val selectPage: (String) -> Unit,
    val selectKey: (String?) -> Unit,
    val dismissNotice: () -> Unit,
) {
    companion object {
        fun of(viewModel: DeckEditorViewModel) = DeckEditorActions(viewModel::selectPage, viewModel::selectKey, viewModel::dismissNotice)
    }
}

/**
 * The deck editor (FOUNDATION skeleton: page tabs and the key grid drawn with the phone's own
 * [DeckKey]). The EDITOR-UI agent owns this file and replaces the body.
 */
@Composable
fun DeckEditorScreen(state: DeckEditorUiState, actions: DeckEditorActions, modifier: Modifier = Modifier) {
    ScreenFrame(title = "Deck", subtitle = state.deckName.ifEmpty { null }, modifier = modifier, scrollable = false) {
        state.notice?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
        when {
            state.loading -> DeckSpinner(contentDescription = "Loading the deck")
            state.unavailable != null -> DeckBanner(state.unavailable, tone = DeckBannerTone.Error)
            else -> {
                val visible = state.pages.filterNot { it.hidden }
                DeckTabs(
                    tabs = visible.map { it.name },
                    selectedIndex = visible.indexOfFirst { it.id == state.selectedPageId }.coerceAtLeast(0),
                    onSelect = { actions.selectPage(visible[it].id) },
                )
                KeyGrid(state, actions)
            }
        }
    }
}

@Composable
private fun KeyGrid(state: DeckEditorUiState, actions: DeckEditorActions) {
    if (state.columns == 0) return
    Column(
        Modifier.widthIn(max = DeckTheme.sizes.keyMax * state.columns).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
    ) {
        state.cells.chunked(state.columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
                row.forEach { cell ->
                    val cellModifier = Modifier.weight(1f).aspectRatio(1f)
                    if (cell.keyId == null) {
                        DeckKeyPlaceholder(cellModifier)
                    } else {
                        DeckKey(
                            label = cell.label,
                            onPress = { actions.selectKey(cell.keyId) },
                            modifier = cellModifier,
                            glyph = cell.glyph,
                            icon = deckSymbol(cell.icon),
                            background = cell.background?.let(::userColour),
                        )
                    }
                }
            }
        }
    }
}

/** "#RRGGBB" (validated by the profile loader) → an opaque colour: user content, not styling. */
internal fun userColour(hex: String): Color? = hex.removePrefix("#").toLongOrNull(radix = 16)?.let { Color(0xFF000000 or it) }
