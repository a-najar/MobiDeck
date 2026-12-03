package dev.youdroid.mobideck.desktop.app.status

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.app.common.StatusDot
import dev.youdroid.mobideck.desktop.app.companion.StatusPill
import dev.youdroid.mobideck.desktop.app.companion.StatusTone
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.pairing.QrMatrix
import kotlin.math.floor

/** Intents of [StatusScreen], bound to [StatusViewModel]. */
class StatusActions(
    val start: () -> Unit,
    val stop: () -> Unit,
    val retry: () -> Unit,
    val rotatePairingCode: () -> Unit,
) {
    companion object {
        fun of(viewModel: StatusViewModel) = StatusActions(
            start = viewModel::start,
            stop = viewModel::stop,
            retry = viewModel::retry,
            rotatePairingCode = viewModel::rotatePairingCode,
        )
    }
}

/**
 * Server status and pairing: start/stop, problems, the pairing code, QR and addresses. Stateless.
 * [webcam] is the phase-5 Webcam card (app/webcam/WebcamCard.kt), below the pairing panel.
 */
@Composable
fun StatusScreen(state: StatusUiState, actions: StatusActions, modifier: Modifier = Modifier, webcam: @Composable () -> Unit = {}) {
    ScreenFrame(
        title = "MobiDeck",
        subtitle = state.serverName?.let { "“$it”" } ?: state.pill.text,
        modifier = modifier,
        actions = {
            StatusPillView(state.pill)
            val running = state.status is ServerStatus.Running || state.status == ServerStatus.Starting
            DeckButton(
                text = if (running) "Stop" else "Start",
                onClick = if (running) actions.stop else actions.start,
                variant = DeckButtonVariant.Secondary,
                enabled = !state.busy,
                leadingIcon = DeckIcons.Power,
            )
        },
    ) {
        state.problem?.let { problem ->
            DeckBanner(problem, tone = DeckBannerTone.Error, action = {
                DeckButton("Retry", onClick = actions.retry, variant = DeckButtonVariant.Ghost, enabled = !state.busy)
            })
        }
        state.configWarning?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
        state.accessibilityWarning?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
        state.discoveryWarning?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
        state.pairingPause?.let { pause ->
            DeckBanner(pause, tone = DeckBannerTone.Warning, action = {
                DeckButton("New code", onClick = actions.rotatePairingCode, variant = DeckButtonVariant.Ghost)
            })
        }
        state.pairingCode?.let { PairingPanel(it, state.addresses, state.pairingQr, actions.rotatePairingCode) }
        webcam() // -- WEBCAM-UI (phase 5) --
    }
}

@Composable
private fun StatusPillView(pill: StatusPill) {
    val colors = DeckTheme.colors
    val dot = when (pill.tone) {
        StatusTone.Ok -> colors.success
        StatusTone.Bad -> colors.danger
        StatusTone.Neutral -> colors.textMuted
    }
    DeckSurface(color = colors.surfaceRaised, shape = DeckTheme.shapes.medium) {
        Row(
            Modifier.padding(horizontal = DeckTheme.spacing.md, vertical = DeckTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
        ) {
            StatusDot(dot)
            DeckText(pill.text, style = DeckTheme.typography.label)
        }
    }
}

@Composable
private fun PairingPanel(code: String, addresses: List<String>, qr: QrMatrix?, onRotate: () -> Unit) {
    DeckSurface(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(DeckTheme.spacing.lg), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.lg)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
                DeckSectionHeader("Pair a phone")
                DeckText(
                    code,
                    style = DeckTheme.typography.display,
                    modifier = Modifier.semantics { contentDescription = "Pairing code ${code.replace(" ", "")}" },
                )
                DeckText(
                    if (qr != null) {
                        "Scan the code with your phone's camera, or open MobiDeck, pick this computer and enter the code. It works once."
                    } else {
                        "Open MobiDeck on your phone, pick this computer and enter the code. It works once."
                    },
                    style = DeckTheme.typography.body,
                    color = DeckTheme.colors.textSecondary,
                )
                if (addresses.isNotEmpty()) {
                    DeckText(
                        "Or connect by address: ${addresses.joinToString("  ·  ")}",
                        style = DeckTheme.typography.caption,
                        color = DeckTheme.colors.textSecondary,
                    )
                }
                DeckButton("New code", onClick = onRotate, variant = DeckButtonVariant.Ghost, leadingIcon = DeckIcons.Refresh)
            }
            qr?.let { PairingQrView(it) }
        }
    }
}

/** Where the modules go in a [side]-px square: whole-pixel cells (no seams between modules), centred, quiet zone included. */
internal data class QrLayout(val cell: Float, val origin: Float)

/** Pure: whole-pixel module size for [modules] plus the quiet zone; [QrLayout.origin] is the first module's pixel offset. */
internal fun qrLayout(side: Float, modules: Int): QrLayout {
    val cells = modules + 2 * QrMatrix.QUIET_ZONE
    val cell = floor(side / cells).coerceAtLeast(1f)
    val margin = floor((side - cell * cells) / 2).coerceAtLeast(0f)
    return QrLayout(cell, margin + QrMatrix.QUIET_ZONE * cell)
}

/** Draws [matrix] with its quiet zone: light background, dark modules (scanners need the contrast). */
@Composable
fun PairingQrView(matrix: QrMatrix, modifier: Modifier = Modifier) {
    val light = DeckTheme.colors.textPrimary
    val dark = DeckTheme.colors.background
    Canvas(
        modifier
            .size(DeckTheme.sizes.tileWidth)
            .background(light, DeckTheme.shapes.small)
            .semantics { contentDescription = "Pairing QR code" },
    ) {
        val layout = qrLayout(size.minDimension, matrix.size)
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (!matrix.dark(x, y)) continue
                drawRect(
                    dark,
                    topLeft = Offset(layout.origin + x * layout.cell, layout.origin + y * layout.cell),
                    size = Size(layout.cell, layout.cell),
                )
            }
        }
    }
}
