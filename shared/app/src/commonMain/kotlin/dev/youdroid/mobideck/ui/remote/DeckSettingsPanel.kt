package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.HapticStrength
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckHapticsFactory
import dev.youdroid.mobideck.designsystem.foundation.DeckHapticEvent
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.StripPosition

/**
 * Deck settings, floating over the keys (opened from the rail's gear). Tapping outside closes it.
 * Choices apply immediately so the user sees the strip move behind the panel.
 */
@Composable
internal fun DeckSettingsPanel(
    stripPosition: StripPosition,
    onStripPositionChange: (StripPosition) -> Unit,
    hapticStrength: HapticStrength,
    onHapticStrengthChange: (HapticStrength) -> Unit,
    releaseClick: Boolean,
    onReleaseClickChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    followFrontmostApp: Boolean = true,
    onFollowFrontmostAppChange: (Boolean) -> Unit = {},
    profileSwitcher: ProfileSwitcherState? = null,
    onSelectProfile: (String) -> Unit = {},
    /** v1.6: opens the clipboard and files panel; null while there is nothing to share between. */
    onOpenRelay: (() -> Unit)? = null,
) {
    val spacing = DeckTheme.spacing
    val hapticsFactory = rememberDeckHapticsFactory()
    Box(
        modifier
            .fillMaxSize()
            .background(DeckTheme.colors.background.copy(alpha = SCRIM_ALPHA))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        DeckSurface(
            Modifier
                .widthIn(max = DeckTheme.sizes.contentMaxWidth)
                .padding(spacing.lg)
                // Swallow taps on the panel itself so they don't dismiss it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            color = DeckTheme.colors.surfaceRaised,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.md)) {
                DeckText(stringResource(Res.string.settings_title), style = DeckTheme.typography.title)
                DeckSectionHeader(stringResource(Res.string.settings_strip_position))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    StripPosition.entries.forEach { position ->
                        DeckButton(
                            text = stringResource(position.labelRes()),
                            onClick = { onStripPositionChange(position) },
                            variant = if (position == stripPosition) DeckButtonVariant.Primary else DeckButtonVariant.Secondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                DeckSectionHeader(stringResource(Res.string.settings_haptics))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    HapticStrength.entries.forEach { strength ->
                        DeckButton(
                            text = stringResource(strength.labelRes()),
                            onClick = {
                                onHapticStrengthChange(strength)
                                // Let the finger feel the choice right away.
                                hapticsFactory.create(strength.intensity, releaseClick = false).perform(DeckHapticEvent.KeyDown)
                            },
                            variant = if (strength == hapticStrength) DeckButtonVariant.Primary else DeckButtonVariant.Secondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                DeckToggleRow(
                    title = stringResource(Res.string.settings_release_click),
                    subtitle = stringResource(Res.string.settings_release_click_hint),
                    checked = releaseClick,
                    onCheckedChange = onReleaseClickChange,
                    enabled = hapticStrength != HapticStrength.Off,
                )
                DeckToggleRow(
                    title = stringResource(Res.string.settings_follow_app),
                    subtitle = stringResource(Res.string.settings_follow_app_hint),
                    checked = followFrontmostApp,
                    onCheckedChange = onFollowFrontmostAppChange,
                )
                profileSwitcher?.let { ProfileSwitcherSection(it, onSelectProfile) }
                if (onOpenRelay != null) {
                    DeckSectionHeader(stringResource(Res.string.settings_relay))
                    DeckSurface(color = DeckTheme.colors.surface, modifier = Modifier.fillMaxWidth()) {
                        DeckListRow(title = stringResource(Res.string.relay_open), leadingIcon = deckSymbol("clipboard"), onClick = onOpenRelay)
                    }
                }
                DeckButton(stringResource(Res.string.settings_done), onClick = onDismiss, variant = DeckButtonVariant.Ghost, modifier = Modifier.align(Alignment.End))
            }
        }
    }
}

private fun HapticStrength.labelRes(): StringResource = when (this) {
    HapticStrength.Off -> Res.string.settings_haptics_off
    HapticStrength.Light -> Res.string.settings_haptics_light
    HapticStrength.Medium -> Res.string.settings_haptics_medium
    HapticStrength.Strong -> Res.string.settings_haptics_strong
}

private fun StripPosition.labelRes(): StringResource = when (this) {
    StripPosition.Bottom -> Res.string.settings_strip_bottom
    StripPosition.Top -> Res.string.settings_strip_top
    StripPosition.Hidden -> Res.string.settings_strip_hidden
}

private const val SCRIM_ALPHA = 0.72f
