package dev.youdroid.mobideck.desktop.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant

/** Intents of [SettingsScreen], bound to [SettingsViewModel]. */
class SettingsActions(
    val setRemoteInput: (Boolean) -> Unit,
    val setPointerSpeed: (Double) -> Unit,
    val setStartAtLogin: (Boolean) -> Unit,
    val requestAccessibility: () -> Unit,
) {
    companion object {
        fun of(viewModel: SettingsViewModel) = SettingsActions(
            viewModel::setRemoteInput,
            viewModel::setPointerSpeed,
            viewModel::setStartAtLogin,
            viewModel::requestAccessibility,
        )
    }
}

/**
 * Settings (FOUNDATION skeleton). The SETTINGS agent owns this file. [decks] is the "Deck content"
 * section owned by the PROFILES-IMAGES agent (`decks/DecksSection.kt`): keep calling it.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
    decks: @Composable () -> Unit = {},
) {
    ScreenFrame(title = "Settings", modifier = modifier) {
        state.error?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
        state.settings.problem?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
        Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
            DeckSectionHeader("This computer")
            if (state.showAccessibility) {
                DeckListRow(
                    title = "Accessibility",
                    subtitle = when (state.accessibility.grant) {
                        AccessibilityGrant.Granted -> "“${state.accessibility.appName}” may press keys and type."
                        AccessibilityGrant.NotGranted -> "Turn on “${state.accessibility.appName}” so keys can press shortcuts and type."
                        AccessibilityGrant.Unknown, AccessibilityGrant.NotRequired -> "Needed for shortcuts, typing and remote input."
                    },
                    trailing = {
                        if (state.accessibility.grant != AccessibilityGrant.Granted) {
                            DeckButton("Grant access…", onClick = actions.requestAccessibility, variant = DeckButtonVariant.Secondary)
                        }
                    },
                )
            }
            DeckToggleRow(
                title = "Remote input",
                subtitle = "Phones may move the pointer and type on this computer.",
                checked = state.settings.remoteInputEnabled,
                onCheckedChange = actions.setRemoteInput,
            )
        }
        decks()
    }
}
