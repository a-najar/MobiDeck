package dev.youdroid.mobideck.desktop.app.firewall

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** Intents of the firewall prompt and Settings row, bound to [FirewallViewModel]. */
class FirewallActions(
    /** [fromPrompt]: the outcome shows in the prompt's place (else in the Settings row). */
    val allow: (fromPrompt: Boolean) -> Unit = {},
    val notNow: () -> Unit = {},
    val dismissBanner: () -> Unit = {},
    val recheck: () -> Unit = {},
    /** Settings: take the rule back (phase 7 review). */
    val remove: () -> Unit = {},
) {
    companion object {
        val NONE = FirewallActions()

        fun of(viewModel: FirewallViewModel) = FirewallActions(
            allow = viewModel::allow,
            notNow = viewModel::notNow,
            dismissBanner = viewModel::dismissBanner,
            recheck = viewModel::refresh,
            remove = viewModel::remove,
        )
    }
}

/**
 * The first-run firewall prompt above the window's screens (Windows, packaged app, rule missing,
 * never answered for this rule), then its outcome until "Got it". Draws nothing otherwise.
 */
@Composable
fun FirewallPromptBanner(state: FirewallUiState, actions: FirewallActions, modifier: Modifier = Modifier) {
    if (!state.bannerVisible) return
    val rule = state.rule ?: return
    // The screens paint their own background below; this strip matches it (as the migration note).
    Box(modifier.fillMaxWidth().background(DeckTheme.colors.background)) {
        val inset = Modifier.padding(start = DeckTheme.spacing.lg, end = DeckTheme.spacing.lg, top = DeckTheme.spacing.md)
        val outcome = state.bannerMessage
        if (outcome != null) {
            DeckBanner(
                message = outcome.text,
                modifier = inset,
                tone = outcome.tone.bannerTone(),
                action = {
                    DeckButton("Got it", onClick = actions.dismissBanner, variant = DeckButtonVariant.Ghost, modifier = Modifier.padding(end = DeckTheme.spacing.sm))
                },
            )
            return@Box
        }
        DeckSurface(inset.fillMaxWidth(), color = DeckTheme.colors.surfaceRaised, shape = DeckTheme.shapes.medium) {
            Column(
                Modifier.padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
            ) {
                DeckText(FIREWALL_PROMPT_TITLE, style = DeckTheme.typography.bodyStrong, modifier = Modifier.semantics { heading() })
                DeckText(firewallPromptText(rule), style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    DeckButton(FIREWALL_NOT_NOW, onClick = actions.notNow, variant = DeckButtonVariant.Ghost, enabled = !state.working)
                    DeckButton(
                        text = if (state.working) "Waiting for Windows…" else FIREWALL_ALLOW,
                        onClick = { actions.allow(true) },
                        variant = DeckButtonVariant.Primary,
                        enabled = state.canAllow,
                    )
                }
            }
        }
    }
}

/** [FirewallPromptBanner] bound to its view model (the shell hosts it). */
@Composable
fun FirewallPromptHost(viewModel: FirewallViewModel) {
    val state by viewModel.state.collectAsState()
    FirewallPromptBanner(state, FirewallActions.of(viewModel))
}

internal fun FirewallTone.bannerTone(): DeckBannerTone = when (this) {
    FirewallTone.Success -> DeckBannerTone.Success
    FirewallTone.Info -> DeckBannerTone.Info
    FirewallTone.Error -> DeckBannerTone.Error
}
