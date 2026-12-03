package dev.youdroid.mobideck.desktop.app.phones

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.app.common.StatusDot
import dev.youdroid.mobideck.desktop.app.companion.deviceSubtitle
import kotlinx.coroutines.delay

/** Refresh period of the "Last seen 5 min ago" texts. */
private const val LAST_SEEN_REFRESH_MS = 30_000L

/**
 * Paired phones (connection dot, two-step remove) and recent key failures. Stateless over
 * [PhonesUiState]; [nowMillis] is the clock the "last seen" texts start from (fixed in screenshots).
 */
@Composable
fun PhonesScreen(
    state: PhonesUiState,
    onRevoke: (deviceId: String) -> Unit,
    modifier: Modifier = Modifier,
    nowMillis: () -> Long = System::currentTimeMillis,
) {
    var now by remember { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(LAST_SEEN_REFRESH_MS)
            now = nowMillis()
        }
    }
    ScreenFrame(title = "Phones", subtitle = phonesSubtitle(state.devices), modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
            DeckSectionHeader("Paired phones")
            if (state.devices.isEmpty()) {
                DeckText("No phones paired yet. Pair one from the Status screen.", style = DeckTheme.typography.body, color = DeckTheme.colors.textSecondary)
            }
            state.devices.forEach { device -> PhoneRow(device, now, onRevoke) }
        }
        if (state.failures.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
                DeckSectionHeader("Recent key failures")
                state.failures.forEach { failure -> DeckListRow(title = failure.keyId, subtitle = failure.message) }
            }
        }
    }
}

/** "2 paired · 1 connected"; pure. */
fun phonesSubtitle(devices: List<DeviceRowState>): String {
    if (devices.isEmpty()) return "None paired"
    val connected = devices.count { it.connected }
    return "${devices.size} paired · $connected connected"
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
