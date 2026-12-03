package dev.youdroid.mobideck.desktop.app.relay

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame

// Phase 4 RELAY-ENDPOINT owns this package: "Send to another computer", the transfers list and the
// Receive section (app/renderer/relay.ts, app/relay-model.ts), with TransfersViewModel over
// AppServices.relay + filePicker. FOUNDATION placeholder until then.

/** Clipboard and files between computers (v1.6 relay). */
@Composable
fun TransfersScreen(modifier: Modifier = Modifier) {
    ScreenFrame("Send to another computer", modifier) {
        DeckText("Transfers between computers arrive in phase 4.", style = DeckTheme.typography.body, color = DeckTheme.colors.textSecondary)
    }
}
