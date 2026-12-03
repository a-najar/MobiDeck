package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.StatusDot

/** Intents of [WebcamCard], bound to [WebcamViewModel]. */
class WebcamActions(
    val openWindow: () -> Unit = {},
    val copyUrl: () -> Unit = {},
    val toggleHowTo: () -> Unit = {},
) {
    companion object {
        fun of(viewModel: WebcamViewModel) = WebcamActions(
            openWindow = { viewModel.onIntent(WebcamIntent.OpenWindow) },
            copyUrl = { viewModel.onIntent(WebcamIntent.CopyUrl) },
            toggleHowTo = { viewModel.onIntent(WebcamIntent.ToggleHowTo) },
        )
    }
}

/** The Status screen's Webcam card bound to its view model (nothing while there is no camera). */
@Composable
fun WebcamCardHost(viewModel: WebcamViewModel) {
    val state by viewModel.state.collectAsState()
    WebcamCard(state, WebcamActions.of(viewModel))
}

/**
 * v1.5 "use the phone as this Mac's webcam" (index.html `#webcam`, renderer/webcam.ts): the pill,
 * the status rows, "Open webcam window", the loopback stream page with "Copy", and how to use it
 * with OBS. Nothing at all when [WebcamUiState.view] is null (no camera). Stateless.
 */
@Composable
fun WebcamCard(state: WebcamUiState, actions: WebcamActions, modifier: Modifier = Modifier) {
    val view = state.view ?: return
    val spacing = DeckTheme.spacing
    DeckSurface(modifier.fillMaxWidth(), shape = DeckTheme.shapes.medium) {
        Column(Modifier.padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.xxs)) {
                    DeckText("Webcam", style = DeckTheme.typography.bodyStrong, modifier = Modifier.semantics { heading() })
                    DeckText("Your phone as this Mac's camera.", style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
                }
                WebcamPill(view.pill, view.tone)
            }
            WebcamRows(view.rows)
            DeckButton(
                "Open webcam window",
                onClick = actions.openWindow,
                leadingIcon = deckSymbol("camera"),
            )
            view.streamUrl?.let { StreamUrl(it, actions.copyUrl) }
            state.message?.let {
                DeckText(
                    it,
                    style = DeckTheme.typography.caption,
                    color = DeckTheme.colors.textSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            HowTo(state.howToOpen, actions.toggleHowTo)
            DeckText(
                "Frames go from the phone to this Mac only, over your local network; the stream is served on 127.0.0.1 only. " +
                    "With the MobiDeck camera extension installed, “MobiDeck Camera” works directly too.",
                style = DeckTheme.typography.caption,
                color = DeckTheme.colors.textSecondary,
            )
        }
    }
}

@Composable
private fun WebcamPill(text: String, tone: WebcamTone) {
    val colors = DeckTheme.colors
    DeckSurface(color = colors.surfaceHigh, shape = DeckTheme.shapes.medium, modifier = Modifier.semantics { contentDescription = "Webcam: $text" }) {
        Row(
            Modifier.padding(horizontal = DeckTheme.spacing.md, vertical = DeckTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
        ) {
            StatusDot(if (tone == WebcamTone.Ok) colors.success else colors.textSecondary)
            DeckText(text, style = DeckTheme.typography.label)
        }
    }
}

/** The reference's `<dl>`: label on the left, value on the right (phone names are user data: plain text). */
@Composable
private fun WebcamRows(rows: List<WebcamRow>) {
    Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
                DeckText(
                    row.label,
                    style = DeckTheme.typography.body,
                    color = DeckTheme.colors.textSecondary,
                    modifier = Modifier.widthIn(min = DeckTheme.sizes.tileWidth),
                )
                DeckText(row.value, style = DeckTheme.typography.body, modifier = Modifier.weight(1f), maxLines = 1)
            }
        }
    }
}

@Composable
private fun StreamUrl(url: String, onCopy: () -> Unit) {
    val spacing = DeckTheme.spacing
    Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
        DeckText("Stream page (this Mac only)", style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            DeckSurface(Modifier.weight(1f), color = DeckTheme.colors.surfaceHigh, shape = DeckTheme.shapes.small) {
                SelectionContainer {
                    DeckText(url, style = DeckTheme.typography.body, maxLines = 1, modifier = Modifier.padding(horizontal = spacing.md, vertical = spacing.sm))
                }
            }
            DeckButton("Copy", onClick = onCopy, variant = DeckButtonVariant.Secondary)
        }
    }
}

@Composable
private fun HowTo(open: Boolean, onToggle: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        // A disclosure (the reference's <details>): the chevron points down while open, and the
        // open/closed state is announced to screen readers.
        DeckButton(
            "Use in Zoom/Meet with OBS",
            onClick = onToggle,
            modifier = Modifier.semantics { stateDescription = if (open) HOW_TO_EXPANDED else HOW_TO_COLLAPSED },
            variant = DeckButtonVariant.Ghost,
            leadingIcon = if (open) DeckIcons.ChevronDown else DeckIcons.ChevronRight,
        )
        if (open) {
            HOW_TO_STEPS.forEachIndexed { index, step ->
                DeckText(
                    "${index + 1}. $step",
                    style = DeckTheme.typography.body,
                    color = DeckTheme.colors.textSecondary,
                    modifier = Modifier.padding(start = DeckTheme.spacing.lg),
                )
            }
        }
    }
}

internal const val HOW_TO_EXPANDED = "Expanded"
internal const val HOW_TO_COLLAPSED = "Collapsed"

internal val HOW_TO_STEPS = listOf(
    "In OBS, add a Browser Source with the URL above at 1280×720 (or a Window Capture of “MobiDeck Webcam” after opening the Webcam window).",
    "Click Start Virtual Camera in OBS.",
    "In Zoom, Meet or FaceTime, pick OBS Virtual Camera.",
    "On the phone, open Webcam mode from the deck rail.",
)
