package dev.youdroid.mobideck.desktop.app.migration

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** The first-run note above the window's screens; draws nothing once dismissed (or when there is none). */
@Composable
fun MigrationNoteBanner(state: MigrationNoteUiState, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val message = state.message ?: return
    // The screens paint their own background below; this strip matches it.
    Box(modifier.fillMaxWidth().background(DeckTheme.colors.background)) {
        DeckBanner(
            message = message,
            modifier = Modifier.padding(start = DeckTheme.spacing.lg, end = DeckTheme.spacing.lg, top = DeckTheme.spacing.md),
            tone = DeckBannerTone.Info,
            action = {
                DeckButton(
                    text = "Got it",
                    onClick = onDismiss,
                    variant = DeckButtonVariant.Ghost,
                    modifier = Modifier.padding(end = DeckTheme.spacing.sm),
                )
            },
        )
    }
}

/** [MigrationNoteBanner] bound to its view model (the shell hosts it). */
@Composable
fun MigrationNoteHost(viewModel: MigrationNoteViewModel) {
    val state by viewModel.state.collectAsState()
    MigrationNoteBanner(state, viewModel::dismiss)
}
