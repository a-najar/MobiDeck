package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.ui.platform.DeckBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.foundation.DeckHapticEvent
import dev.youdroid.mobideck.designsystem.foundation.LocalDeckHaptics
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.Computer
import dev.youdroid.mobideck.domain.remote.ComputerStatus

/** v1.6 computer intents: switch tabs, add one, and the long-press menu. */
@Immutable
class ComputerActions(
    val onSwitch: (String) -> Unit,
    val onAdd: () -> Unit,
    val onCloseAdd: () -> Unit,
    val onDisconnect: (String) -> Unit,
    val onForget: (String) -> Unit,
) {
    companion object {
        val None = ComputerActions({}, {}, {}, {}, {})
    }
}

/**
 * The computer tabs, a strip beside the rail (a column in landscape, a row above the rail in
 * portrait). One tab per computer, then "+", and at the far end the clipboard panel when two
 * relay computers are connected. Only shown with two or more computers; with one, the rail itself
 * carries the "+" ([AddComputerButton]).
 */
@Composable
internal fun ComputerTabsStrip(
    computers: List<Computer>,
    activeId: String?,
    vertical: Boolean,
    actions: ComputerActions,
    onMenu: (String) -> Unit,
    onClipboard: (() -> Unit)?,
) {
    val spacing = DeckTheme.spacing
    val content: @Composable (flexSpace: @Composable () -> Unit) -> Unit = { flexSpace ->
        computers.forEach { computer ->
            ComputerTab(computer, active = computer.id == activeId, onClick = { actions.onSwitch(computer.id) }, onLongClick = { onMenu(computer.id) })
        }
        AddComputerButton(actions.onAdd)
        flexSpace()
        if (onClipboard != null) ClipboardRailButton(onClipboard)
    }
    val stripModifier = Modifier.background(DeckTheme.colors.surface)
    if (vertical) {
        Column(
            stripModifier.fillMaxHeight().width(DeckTheme.sizes.deckRail).padding(vertical = spacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) { content { Spacer(Modifier.weight(1f)) } }
    } else {
        Row(
            stripModifier.fillMaxWidth().height(DeckTheme.sizes.deckRail).padding(horizontal = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) { content { Spacer(Modifier.weight(1f)) } }
    }
}

@Composable
internal fun AddComputerButton(onAdd: () -> Unit) {
    DeckIconButton(DeckIcons.Plus, stringResource(Res.string.computers_add), onClick = onAdd)
}

@Composable
internal fun ClipboardRailButton(onOpen: () -> Unit) {
    val icon = deckSymbol("clipboard") ?: return
    DeckIconButton(icon, stringResource(Res.string.relay_open), onClick = onOpen)
}

/**
 * One computer: its initial (or a computer symbol), a status dot, and the active one lifted onto
 * `surfaceHigh` with an accent bar. Tap switches; long-press opens [ComputerMenu].
 */
@Composable
internal fun ComputerTab(computer: Computer, active: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val shape = DeckTheme.shapes.medium
    val haptics = LocalDeckHaptics.current
    val description = stringResource(Res.string.computers_tab_description, computer.name, stringResource(computer.status.labelRes()))
    val initial = computer.name.firstOrNull { it.isLetterOrDigit() }?.uppercase()
    Box(
        Modifier
            .size(DeckTheme.sizes.minTouchTarget)
            .background(if (active) DeckTheme.colors.surfaceHigh else Color.Transparent, shape)
            .combinedClickable(
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                role = Role.Tab,
                onLongClickLabel = stringResource(Res.string.computers_tab_options),
                onLongClick = {
                    haptics.perform(DeckHapticEvent.Hold)
                    onLongClick()
                },
                onClick = onClick,
            )
            .semantics {
                selected = active
                contentDescription = description
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            val tint = if (active) DeckTheme.colors.textPrimary else DeckTheme.colors.textSecondary
            if (initial != null) {
                DeckText(initial, style = DeckTheme.typography.heading, color = tint, maxLines = 1)
            } else {
                DeckIcon(DeckIcons.Computer, contentDescription = null, tint = tint)
            }
            StatusDot(computer.status, Modifier.align(Alignment.TopEnd).padding(DeckTheme.spacing.xs))
            if (active) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = DeckTheme.spacing.xs)
                        .size(width = DeckTheme.sizes.iconSmall, height = DeckTheme.sizes.keyAccentBar)
                        .background(DeckTheme.colors.accent, DeckTheme.shapes.pill),
                )
            }
        }
    }
}

/** Green while connected, amber while (re)connecting, muted while offline. */
@Composable
private fun StatusDot(status: ComputerStatus, modifier: Modifier = Modifier) {
    val color = when (status) {
        ComputerStatus.Connected -> DeckTheme.colors.success
        ComputerStatus.Reconnecting -> DeckTheme.colors.warning
        ComputerStatus.Offline -> DeckTheme.colors.textMuted
    }
    Box(modifier.size(DeckTheme.sizes.statusDot).background(color, DeckTheme.shapes.pill))
}

private fun ComputerStatus.labelRes(): StringResource = when (this) {
    ComputerStatus.Connected -> Res.string.computers_status_connected
    ComputerStatus.Reconnecting -> Res.string.computers_status_reconnecting
    ComputerStatus.Offline -> Res.string.computers_status_offline
}

/** Long-press on a tab: the full name, then Disconnect or Forget. Tap outside or Back closes it. */
@Composable
internal fun ComputerMenu(computer: Computer, onDisconnect: () -> Unit, onForget: () -> Unit, onDismiss: () -> Unit) {
    OverlayPanel(onDismiss) {
        DeckText(computer.name, style = DeckTheme.typography.title)
        DeckText(stringResource(computer.status.labelRes()), style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
        DeckText(stringResource(Res.string.computers_menu_hint), color = DeckTheme.colors.textSecondary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
            DeckButton(stringResource(Res.string.computers_menu_disconnect), onClick = onDisconnect, variant = DeckButtonVariant.Secondary, modifier = Modifier.weight(1f))
            DeckButton(stringResource(Res.string.computers_menu_forget), onClick = onForget, variant = DeckButtonVariant.Danger, modifier = Modifier.weight(1f))
        }
        DeckButton(stringResource(Res.string.remote_cancel), onClick = onDismiss, variant = DeckButtonVariant.Ghost, modifier = Modifier.align(Alignment.End))
    }
}

/**
 * A panel floating over the deck on a scrim (like the settings panel): tap outside or Back to close.
 * The content scrolls when the screen is short (landscape phones).
 */
@Composable
internal fun OverlayPanel(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DeckBackHandler(onBack = onDismiss)
    val spacing = DeckTheme.spacing
    Box(
        Modifier
            .fillMaxSize()
            .background(DeckTheme.colors.background.copy(alpha = OVERLAY_SCRIM_ALPHA))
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
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(spacing.lg),
                verticalArrangement = Arrangement.spacedBy(spacing.md),
                content = content,
            )
        }
    }
}

private const val OVERLAY_SCRIM_ALPHA = 0.72f

private val PreviewComputers = listOf(
    Computer("c1", "Studio Mac", "s1", ComputerStatus.Connected, hasDeck = true, canRelay = true),
    Computer("c2", "Gaming PC", "s2", ComputerStatus.Reconnecting, hasDeck = true, canRelay = true),
    Computer("c3", "Laptop", "s3", ComputerStatus.Offline, hasDeck = false, canRelay = false),
)

@Preview(widthDp = 64, heightDp = 360)
@Composable
private fun ComputerTabsVerticalPreview() = DeckTheme {
    ComputerTabsStrip(PreviewComputers, "c1", vertical = true, ComputerActions.None, onMenu = {}, onClipboard = {})
}

@Preview(widthDp = 400, heightDp = 64)
@Composable
private fun ComputerTabsHorizontalPreview() = DeckTheme {
    ComputerTabsStrip(PreviewComputers, "c2", vertical = false, ComputerActions.None, onMenu = {}, onClipboard = {})
}
