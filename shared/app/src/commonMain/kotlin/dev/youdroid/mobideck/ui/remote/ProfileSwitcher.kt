package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DeckProfileSummary
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.ServerFeatures

/** The desktop's decks for the settings panel. The active deck is global to the desktop. */
@Immutable
data class ProfileSwitcherState(val profiles: DeckProfiles)

/**
 * Null unless the connected desktop advertises `profiles` and has sent its list: an older
 * desktop would answer `selectProfile` with BAD_MESSAGE, so the switcher isn't offered then.
 */
internal fun RemoteDeckUiState.profileSwitcher(): ProfileSwitcherState? {
    if (connection !is ConnectionState.Connected || ServerFeatures.PROFILES !in serverFeatures) return null
    val list = profiles?.takeIf { it.profiles.isNotEmpty() } ?: return null
    return ProfileSwitcherState(list)
}

@Composable
internal fun ProfileSwitcherSection(state: ProfileSwitcherState, onSelectProfile: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        DeckSectionHeader(stringResource(Res.string.settings_profiles))
        DeckSurface(color = DeckTheme.colors.surface, modifier = Modifier.fillMaxWidth()) {
            Column {
                state.profiles.profiles.forEachIndexed { index, profile ->
                    if (index > 0) DeckDivider()
                    val active = profile.id == state.profiles.activeId
                    DeckListRow(
                        title = profile.name,
                        leadingIcon = deckSymbol(if (active) "layers" else "profile"),
                        onClick = { if (!active) onSelectProfile(profile.id) },
                        modifier = Modifier.semantics { selected = active },
                    ) {
                        if (active) {
                            DeckText(
                                stringResource(Res.string.settings_profiles_active),
                                style = DeckTheme.typography.label,
                                color = DeckTheme.colors.textPrimary,
                            )
                        }
                    }
                }
            }
        }
        DeckText(
            stringResource(Res.string.settings_profiles_hint),
            style = DeckTheme.typography.caption,
            color = DeckTheme.colors.textSecondary,
        )
    }
}

@Preview(widthDp = 400, heightDp = 360)
@Composable
private fun ProfileSwitcherPreview() = DeckTheme {
    DeckSurface(color = DeckTheme.colors.surfaceRaised) {
        ProfileSwitcherSection(
            ProfileSwitcherState(
                DeckProfiles(
                    "streaming",
                    listOf(DeckProfileSummary("default", "My Deck"), DeckProfileSummary("streaming", "Streaming"), DeckProfileSummary("coding", "Coding")),
                ),
            ),
            onSelectProfile = {},
            modifier = Modifier.padding(DeckTheme.spacing.lg),
        )
    }
}
