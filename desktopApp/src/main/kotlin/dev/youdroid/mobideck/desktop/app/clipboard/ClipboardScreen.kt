package dev.youdroid.mobideck.desktop.app.clipboard

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame

// Phase 4 CLIPBOARD owns this package: the clipboard history switch and the snippet library
// (app/renderer/clipboard.ts), with ClipboardViewModel over AppServices.clipboardHistory + editor.
// FOUNDATION placeholder until then.

/** Clipboard history and snippets. */
@Composable
fun ClipboardScreen(modifier: Modifier = Modifier) {
    ScreenFrame("Clipboard & snippets", modifier) {
        DeckText("Clipboard history and snippets arrive in phase 4.", style = DeckTheme.typography.body, color = DeckTheme.colors.textSecondary)
    }
}
