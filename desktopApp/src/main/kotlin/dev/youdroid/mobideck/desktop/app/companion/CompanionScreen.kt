package dev.youdroid.mobideck.desktop.app.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import kotlinx.coroutines.delay

/** Refresh period of the "Last seen 5 min ago" texts. */
private const val LAST_SEEN_REFRESH_MS = 30_000L

/**
 * The companion's main window: server status, pairing code, paired phones. Stateless over
 * [CompanionUiState]; every action goes back through [actions].
 */
@Composable
fun CompanionScreen(state: CompanionUiState, actions: CompanionActions, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(DeckTheme.colors.background), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = DeckTheme.sizes.contentMaxWidth)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(DeckTheme.spacing.xl),
            verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.lg),
        ) {
            Header(state, actions)
            state.problem?.let { problem ->
                DeckBanner(problem, tone = DeckBannerTone.Error, action = {
                    DeckButton("Retry", onClick = actions.retry, variant = DeckButtonVariant.Ghost, enabled = !state.busy)
                })
            }
            state.configWarning?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
            state.accessibilityWarning?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
            state.discoveryWarning?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
            state.pairingCode?.let { PairingPanel(it, state.addresses, actions.rotatePairingCode) }
            PhonesSection(state.devices, actions.requestRevoke)
            if (state.failures.isNotEmpty()) FailuresSection(state.failures)
        }
    }
}

/** Intents of [CompanionScreen], bound to [CompanionViewModel] in Main.kt. */
class CompanionActions(
    val start: () -> Unit,
    val stop: () -> Unit,
    val retry: () -> Unit,
    val rotatePairingCode: () -> Unit,
    val requestRevoke: (deviceId: String) -> Unit,
) {
    companion object {
        fun of(viewModel: CompanionViewModel) = CompanionActions(
            start = viewModel::start,
            stop = viewModel::stop,
            retry = viewModel::retry,
            rotatePairingCode = viewModel::rotatePairingCode,
            requestRevoke = viewModel::requestRevoke,
        )
    }
}

@Composable
private fun Header(state: CompanionUiState, actions: CompanionActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
        Column(Modifier.weight(1f)) {
            DeckText("MobiDeck", style = DeckTheme.typography.title)
            DeckText(
                state.serverName?.let { "“$it”" } ?: state.pill.text,
                style = DeckTheme.typography.body,
                color = DeckTheme.colors.textSecondary,
                maxLines = 1,
            )
        }
        StatusPillView(state.pill)
        val running = state.status is ServerStatus.Running || state.status == ServerStatus.Starting
        DeckButton(
            text = if (running) "Stop" else "Start",
            onClick = if (running) actions.stop else actions.start,
            variant = DeckButtonVariant.Secondary,
            enabled = !state.busy,
            leadingIcon = DeckIcons.Power,
        )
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
private fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(DeckTheme.sizes.statusDot).background(color, CircleShape))
}

@Composable
private fun PairingPanel(code: String, addresses: List<String>, onRotate: () -> Unit) {
    DeckSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(DeckTheme.spacing.lg), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
            DeckSectionHeader("Pairing code")
            DeckText(
                code,
                style = DeckTheme.typography.display,
                modifier = Modifier.semantics { contentDescription = "Pairing code ${code.replace(" ", "")}" },
            )
            DeckText(
                "Open MobiDeck on your phone, pick this computer and enter the code. It works once.",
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
    }
}

@Composable
private fun PhonesSection(devices: List<DeviceRowState>, onRevoke: (String) -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(LAST_SEEN_REFRESH_MS)
            now = System.currentTimeMillis()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        DeckSectionHeader("Paired phones")
        if (devices.isEmpty()) {
            DeckText("No phones paired yet.", style = DeckTheme.typography.body, color = DeckTheme.colors.textSecondary)
        }
        devices.forEach { device -> PhoneRow(device, now, onRevoke) }
    }
}

@Composable
private fun FailuresSection(failures: List<FailureRowState>) {
    Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        DeckSectionHeader("Recent key failures")
        failures.forEach { failure -> DeckListRow(title = failure.keyId, subtitle = failure.message) }
    }
}

@Composable
private fun PhoneRow(device: DeviceRowState, nowMillis: Long, onRevoke: (String) -> Unit) {
    val colors = DeckTheme.colors
    DeckListRow(
        title = device.name,
        subtitle = deviceSubtitle(device.connected, device.lastSeenAt, nowMillis),
        trailing = {
            StatusDot(
                if (device.connected) colors.success else colors.textMuted,
                Modifier.semantics { contentDescription = if (device.connected) "Connected" else "Not connected" },
            )
            DeckButton(
                text = if (device.armed) "Confirm" else "Remove",
                onClick = { onRevoke(device.deviceId) },
                variant = if (device.armed) DeckButtonVariant.Danger else DeckButtonVariant.Ghost,
            )
        },
    )
}
