package dev.youdroid.mobideck.desktop.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSlider
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.app.common.StatusDot
import dev.youdroid.mobideck.desktop.app.firewall.FIREWALL_REMOVE
import dev.youdroid.mobideck.desktop.app.firewall.FIREWALL_REMOVE_NOTE
import dev.youdroid.mobideck.desktop.app.firewall.FIREWALL_ROW_TITLE
import dev.youdroid.mobideck.desktop.app.firewall.FirewallActions
import dev.youdroid.mobideck.desktop.app.firewall.FirewallUiState
import dev.youdroid.mobideck.desktop.app.firewall.bannerTone
import dev.youdroid.mobideck.desktop.app.firewall.firewallRowText
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus
import dev.youdroid.mobideck.desktop.server.settings.AccessibilityGrant

/** Intents of [SettingsScreen], bound to [SettingsViewModel]. */
class SettingsActions(
    val setRemoteInput: (Boolean) -> Unit,
    /** Saves the speed the slider was released at. */
    val setPointerSpeed: (Double) -> Unit,
    val setStartAtLogin: (Boolean) -> Unit,
    val requestAccessibility: () -> Unit,
    /** Phase 6: "Allow in System Settings" for a login item waiting for approval. */
    val openLoginItemSettings: () -> Unit = {},
) {
    companion object {
        fun of(viewModel: SettingsViewModel) = SettingsActions(
            viewModel::setRemoteInput,
            viewModel::setPointerSpeed,
            viewModel::setStartAtLogin,
            viewModel::requestAccessibility,
            viewModel::openLoginItemSettings,
        )
    }
}

/**
 * Settings, as the Electron window's Settings tab (index.html `#settings-view`): "This computer"
 * (Accessibility, Remote input with the pointer speed, Start at login) and then the [decks] section
 * (`decks/DecksSection.kt`, with its own "Decks" header). Stateless apart from
 * the slider's in-drag position.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
    decks: @Composable () -> Unit = {},
    // WIN-PACKAGING (phase 7): the "Phones on this network" row (Windows Defender Firewall); hidden elsewhere.
    firewall: FirewallUiState = FirewallUiState(),
    firewallActions: FirewallActions = FirewallActions.NONE,
) {
    ScreenFrame(title = "Settings", modifier = modifier) {
        state.settings.problem?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
        Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
            DeckSectionHeader("This computer")
            if (state.showAccessibility) AccessibilityCard(state, actions.requestAccessibility)
            RemoteInputCard(state, actions)
            StartAtLoginCard(state, actions)
            if (firewall.showInSettings) FirewallCard(firewall, firewallActions) // WIN-PACKAGING
            state.error?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
        }
        // The decks section draws its own "Decks" header (with New deck / Import…).
        decks()
    }
}

@Composable
private fun AccessibilityCard(state: SettingsUiState, onGrant: () -> Unit) {
    val grant = state.accessibility.grant
    SettingsCard {
        CardHead(
            title = "Accessibility",
            description = "Needed for hotkey and text keys, and for remote input.",
        ) {
            when (grant) {
                AccessibilityGrant.Granted -> AllowedTag()
                AccessibilityGrant.NotGranted, AccessibilityGrant.Unknown -> DeckButton(
                    text = if (state.waitingForGrant) "Checking…" else "Grant access…",
                    onClick = onGrant,
                    variant = if (grant == AccessibilityGrant.NotGranted) DeckButtonVariant.Primary else DeckButtonVariant.Secondary,
                )
                AccessibilityGrant.NotRequired -> Unit
            }
        }
        state.accessibilityHelp?.let { CardFoot(it) }
        if (grant == AccessibilityGrant.Unknown) CardFoot("MobiDeck could not check the permission; if keys don't press, grant access.")
    }
}

/** Phase 6: the real login item — toggle, "Allow in System Settings" while macOS waits for approval, or why it is unavailable. */
@Composable
private fun StartAtLoginCard(state: SettingsUiState, actions: SettingsActions) {
    SettingsCard {
        DeckToggleRow(
            title = "Start at login",
            subtitle = "Start MobiDeck in the background when you log in.",
            checked = state.settings.startAtLogin,
            onCheckedChange = actions.setStartAtLogin,
            enabled = state.startAtLoginAvailable,
        )
        if (state.loginNeedsApproval) {
            DeckDivider()
            CardHead(title = "Allow in the background", description = state.startAtLoginHelp.orEmpty()) {
                DeckButton(
                    text = if (state.waitingForLoginApproval) "Checking…" else "Allow in System Settings",
                    onClick = actions.openLoginItemSettings,
                    variant = DeckButtonVariant.Primary,
                )
            }
        } else {
            state.startAtLoginHelp?.let { CardFoot(it) }
        }
    }
}

@Composable
private fun RemoteInputCard(state: SettingsUiState, actions: SettingsActions) {
    SettingsCard {
        DeckToggleRow(
            title = "Remote input",
            subtitle = "Trackpad & keyboard mode on your phone.",
            checked = state.settings.remoteInputEnabled,
            onCheckedChange = actions.setRemoteInput,
        )
        DeckDivider()
        PointerSpeedField(state, actions.setPointerSpeed)
        CardFoot(
            "Off by default. While on, every paired phone can move this computer's pointer, click and type. " +
                "On macOS it needs the same Accessibility permission as hotkeys.",
        )
    }
}

@Composable
private fun PointerSpeedField(state: SettingsUiState, onCommit: (Double) -> Unit) {
    // The position while the thumb is held; saved (and cleared) on release.
    var dragging by remember { mutableStateOf<Double?>(null) }
    val enabled = state.pointerSpeedEnabled
    val shown = dragging ?: state.pointerSpeed
    Column(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha)
            .padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeckText("Pointer speed", style = DeckTheme.typography.bodyStrong, modifier = Modifier.weight(1f))
            DeckText(pointerSpeedLabel(shown), style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
        }
        DeckSlider(
            value = pointerSpeedFraction(shown),
            onValueChange = { if (enabled) dragging = pointerSpeedAt(it) },
            onValueChangeFinished = {
                dragging?.let(onCommit)
                dragging = null
            },
            contentDescription = "Pointer speed",
            step = POINTER_SPEED_SLIDER_STEP,
            modifier = Modifier.fillMaxWidth().height(DeckTheme.sizes.minTouchTarget),
        )
    }
}

/** A card of the Settings tab (styles.css `.card`): raised surface, rows inside. */
@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    DeckSurface(Modifier.fillMaxWidth(), shape = DeckTheme.shapes.medium) {
        Column(Modifier.padding(vertical = DeckTheme.spacing.sm), content = content)
    }
}

/** `.card-head` + `.card-desc`: title and description on the left, the control on the right. */
@Composable
private fun CardHead(title: String, description: String, trailing: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.lg),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xxs)) {
            DeckText(title, style = DeckTheme.typography.bodyStrong, modifier = Modifier.semantics { heading() })
            DeckText(description, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
        }
        trailing()
    }
}

@Composable
private fun CardFoot(text: String) {
    DeckText(
        text,
        style = DeckTheme.typography.caption,
        color = DeckTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
    )
}

/** `.pill.ok` "Allowed". */
@Composable
private fun AllowedTag() {
    DeckSurface(color = DeckTheme.colors.surfaceRaised, shape = DeckTheme.shapes.pill) {
        Row(
            Modifier.padding(horizontal = DeckTheme.spacing.md, vertical = DeckTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
        ) {
            StatusDot(DeckTheme.colors.success)
            DeckText("Allowed", style = DeckTheme.typography.label)
        }
    }
}

// WIN-PACKAGING (phase 7): Windows Defender Firewall's rule for the server port and mDNS.
@Composable
private fun FirewallCard(state: FirewallUiState, actions: FirewallActions) {
    SettingsCard {
        CardHead(title = FIREWALL_ROW_TITLE, description = firewallRowText(state)) {
            when (state.status) {
                FirewallStatus.Allowed -> {
                    AllowedTag()
                    DeckButton(
                        text = if (state.working) "Waiting for Windows…" else FIREWALL_REMOVE,
                        onClick = actions.remove,
                        variant = DeckButtonVariant.Secondary,
                        enabled = state.canRemove,
                    )
                }
                FirewallStatus.Missing -> DeckButton(
                    text = if (state.working) "Waiting for Windows…" else "Allow…",
                    onClick = { actions.allow(false) },
                    variant = DeckButtonVariant.Primary,
                    enabled = state.canAllow,
                )
                is FirewallStatus.Unknown -> DeckButton(
                    text = if (state.working) "Checking…" else "Check again",
                    onClick = actions.recheck,
                    variant = DeckButtonVariant.Secondary,
                    enabled = !state.working,
                )
                else -> Unit
            }
        }
        state.settingsMessage?.let { message ->
            DeckBanner(
                message.text,
                modifier = Modifier.padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
                tone = message.tone.bannerTone(),
            )
        }
        if (state.status == FirewallStatus.Missing) {
            CardFoot("Adds one inbound rule for this app (private and domain networks); Windows asks for an administrator's OK.")
        }
        if (state.status == FirewallStatus.Allowed) CardFoot(FIREWALL_REMOVE_NOTE)
    }
}
