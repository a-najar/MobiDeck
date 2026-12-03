package dev.youdroid.mobideck.desktop.app.decks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** The Settings screen's "Decks" section (FOUNDATION skeleton). Owned by the PROFILES-IMAGES agent. */
@Composable
fun DecksSection(state: DecksUiState, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        DeckSectionHeader("Decks")
        state.error?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
        state.profiles.profiles.forEach { deck ->
            DeckListRow(
                title = deck.name,
                subtitle = when {
                    !deck.valid -> deck.error ?: "Has errors"
                    deck.active -> "On your phones now"
                    else -> null
                },
                onClick = if (deck.valid && !deck.active) ({ onSelect(deck.id) }) else null,
                trailing = { if (deck.active) DeckText("Active", style = DeckTheme.typography.label, color = DeckTheme.colors.accent) },
            )
        }
    }
}
