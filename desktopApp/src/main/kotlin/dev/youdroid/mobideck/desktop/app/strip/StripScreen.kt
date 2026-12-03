package dev.youdroid.mobideck.desktop.app.strip

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckToggle
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.server.strip.ControlId

/** Intents of [StripScreen], bound to [StripViewModel]. */
class StripActions(
    val setVisible: (Boolean) -> Unit = {},
    val setEnabled: (Boolean) -> Unit = {},
    val setEscape: (Boolean) -> Unit = {},
    val setFunctionKeys: (Boolean) -> Unit = {},
    val toggleControl: (ControlId) -> Unit = {},
    val moveControl: (ControlId, Int) -> Unit = { _, _ -> },
    val dismissError: () -> Unit = {},
) {
    companion object {
        fun of(viewModel: StripViewModel) = StripActions(
            viewModel::setVisible,
            viewModel::setEnabled,
            viewModel::setEscape,
            viewModel::setFunctionKeys,
            viewModel::toggleControl,
            viewModel::moveControl,
            viewModel::dismissError,
        )
    }
}

/**
 * The Touch strip, as the Electron window's Touch strip tab (index.html `#strip-view`): a live
 * preview of what phones show, the strip switches, and the control strip (tick to show, arrows to
 * order). Per-app buttons stay in profile.json (`touchStrip.apps`). Stateless.
 */
@Composable
fun StripScreen(state: StripUiState, actions: StripActions, modifier: Modifier = Modifier) {
    DisposableEffect(Unit) {
        actions.setVisible(true)
        onDispose { actions.setVisible(false) }
    }
    ScreenFrame(title = "Touch strip", subtitle = "The strip under the keys on your phone", modifier = modifier) {
        PreviewCard(state)
        state.unavailable?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
        state.error?.let { DeckBanner(it, tone = DeckBannerTone.Error, action = { DeckButton("Dismiss", onClick = actions.dismissError, variant = DeckButtonVariant.Ghost) }) }
        state.settings?.let { settings ->
            Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
                DeckSectionHeader("Strip")
                Card {
                    DeckToggleRow("Show the Touch strip on phones", settings.enabled, actions.setEnabled, enabled = !state.busy)
                    DeckDivider()
                    DeckToggleRow("Esc key on the left", settings.escape, actions.setEscape, enabled = !state.busy && settings.enabled)
                    DeckDivider()
                    DeckToggleRow(
                        "Function keys F1–F12",
                        settings.functionKeys,
                        actions.setFunctionKeys,
                        subtitle = "The phone's fn button",
                        enabled = !state.busy && settings.enabled,
                    )
                }
                DeckSectionHeader("Control strip")
                Card {
                    Caption("The controls on the right. Tick to show, use the arrows to order them.")
                    state.controlRows.forEachIndexed { index, row ->
                        if (index > 0) DeckDivider()
                        ControlRow(row, enabled = !state.busy && settings.enabled, actions)
                    }
                }
                Caption(
                    "The middle of the strip follows the app in front: browsers get Back, Forward and Reload; Finder, terminals, " +
                        "code editors, Messages, Music and Notes get their own buttons; other apps get media buttons. Your own buttons " +
                        "for an app go in touchStrip.apps in profile.json (by app name, bundle id or Windows exe name).",
                )
            }
        }
    }
}

@Composable
private fun PreviewCard(state: StripUiState) {
    Card {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md),
        ) {
            DeckText("Preview", style = DeckTheme.typography.bodyStrong, modifier = Modifier.semantics { heading() })
            DeckText(
                state.appText,
                style = DeckTheme.typography.caption,
                color = DeckTheme.colors.textSecondary,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
        }
        TouchBar(state)
        Caption(state.statusText)
    }
}

/** The bar itself: a dark strip of chips (styles.css `.touchbar`). */
@Composable
private fun TouchBar(state: StripUiState) {
    val spacing = DeckTheme.spacing
    DeckSurface(
        Modifier.fillMaxWidth().padding(horizontal = spacing.lg).height(BAR_HEIGHT).semantics { contentDescription = "Touch strip preview" },
        shape = DeckTheme.shapes.medium,
        color = DeckTheme.colors.background,
    ) {
        if (state.disabled) {
            DeckText(
                "The Touch strip is off: phones show no strip.",
                style = DeckTheme.typography.caption,
                color = DeckTheme.colors.textSecondary,
                modifier = Modifier.align(Alignment.Center),
            )
            return@DeckSurface
        }
        val bar = state.bar
        Row(
            Modifier.fillMaxHeight().horizontalScroll(rememberScrollState()).padding(horizontal = spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.xxs + spacing.xxs),
        ) {
            bar.escape?.let { Chip(it, withLabel = true) }
            if (bar.functionKeys) Chip(StripChip(StripChip.Kind.Button, "Function keys", icon = "fn"))
            BarDivider()
            bar.items.forEach { Chip(it) }
            BarDivider()
            bar.controls.forEach { Chip(it) }
        }
    }
}

@Composable
private fun BarDivider() {
    Box(Modifier.width(1.dp).height(CHIP_HEIGHT - 8.dp).background(DeckTheme.colors.textMuted))
}

@Composable
private fun Chip(chip: StripChip, withLabel: Boolean = false) {
    val spacing = DeckTheme.spacing
    val symbol = deckSymbol(chip.icon)
    DeckSurface(
        Modifier.height(CHIP_HEIGHT).widthIn(min = CHIP_HEIGHT).semantics { contentDescription = chip.label },
        shape = DeckTheme.shapes.small,
        color = DeckTheme.colors.surfaceRaised,
    ) {
        Row(
            Modifier.fillMaxHeight().padding(horizontal = spacing.xs + spacing.xxs).align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            when {
                symbol != null -> DeckIcon(symbol, contentDescription = null, size = DeckTheme.sizes.iconSmall)
                chip.glyph != null -> DeckText(chip.glyph, style = DeckTheme.typography.body)
            }
            when (chip.kind) {
                StripChip.Kind.Slider -> Level(chip.value ?: 0.0)
                StripChip.Kind.Scrubber -> DeckText(chip.glyphs.orEmpty(), style = DeckTheme.typography.body, maxLines = 1)
                StripChip.Kind.Button -> if (withLabel || (symbol == null && chip.glyph == null)) {
                    DeckText(chip.label, style = DeckTheme.typography.label, maxLines = 1)
                }
            }
            chip.background?.let { Box(Modifier.size(width = 3.dp, height = CHIP_HEIGHT - 12.dp).background(parseHex(it))) }
        }
    }
}

/** A slider's level bar. */
@Composable
private fun Level(value: Double) {
    Box(Modifier.width(LEVEL_WIDTH).height(4.dp).background(DeckTheme.colors.textMuted, DeckTheme.shapes.pill)) {
        Box(Modifier.width(LEVEL_WIDTH * value.toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(DeckTheme.colors.accent, DeckTheme.shapes.pill))
    }
}

@Composable
private fun ControlRow(row: StripControlRow, enabled: Boolean, actions: StripActions) {
    val spacing = DeckTheme.spacing
    Row(
        Modifier.fillMaxWidth().padding(horizontal = spacing.lg, vertical = spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
            DeckToggle(checked = row.shown, onCheckedChange = { actions.toggleControl(row.id) }, enabled = enabled)
            deckSymbol(row.icon)?.let { DeckIcon(it, contentDescription = null, size = DeckTheme.sizes.iconSmall) }
            DeckText(
                row.name,
                style = DeckTheme.typography.body,
                color = if (row.shown) DeckTheme.colors.textPrimary else DeckTheme.colors.textSecondary,
            )
        }
        DeckIconButton(deckSymbol("back") ?: DeckIcons.Home, "Move left: ${row.name}", onClick = { actions.moveControl(row.id, -1) }, enabled = enabled && row.canMoveLeft)
        DeckIconButton(deckSymbol("forward") ?: DeckIcons.ChevronRight, "Move right: ${row.name}", onClick = { actions.moveControl(row.id, 1) }, enabled = enabled && row.canMoveRight)
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    DeckSurface(Modifier.fillMaxWidth(), shape = DeckTheme.shapes.medium) {
        Column(Modifier.padding(vertical = DeckTheme.spacing.sm), content = content)
    }
}

@Composable
private fun Caption(text: String) {
    DeckText(
        text,
        style = DeckTheme.typography.caption,
        color = DeckTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
    )
}

private fun parseHex(hex: String): Color = hex.removePrefix("#").toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: Color.Transparent

private val BAR_HEIGHT = 46.dp
private val CHIP_HEIGHT = 34.dp
private val LEVEL_WIDTH = 32.dp
