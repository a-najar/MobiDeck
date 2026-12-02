package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.parsePairingLink
import dev.youdroid.mobideck.platform.LocalPlatformServices
import dev.youdroid.mobideck.platform.camera.CameraAccess
import dev.youdroid.mobideck.platform.camera.QrScanner
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.ui.platform.DeckBackHandler
import org.jetbrains.compose.resources.stringResource

/**
 * Scan the QR code the desktop shows. Phone camera apps and Lens don't open `mobideck://` links,
 * so the app reads the code itself and hands the link to the same confirmation screen a tapped
 * link would reach — scanning never pairs by itself.
 *
 * The camera permission is asked here, with an explanation, only when the user chose to scan.
 * The camera itself is the platform's [QrScanner] (CameraX + ZXing on Android, AVFoundation on iOS).
 */
@Composable
internal fun QrScanPane(
    onLink: (String) -> Unit,
    onCancel: () -> Unit,
    scanner: QrScanner = LocalPlatformServices.current.qrScanner,
) {
    DeckBackHandler(onBack = onCancel)
    var access by remember { mutableStateOf(scanner.cameraAccess()) }
    var refused by rememberSaveable { mutableStateOf(false) }
    var notMobiDeck by remember { mutableStateOf(false) }
    val requestCamera = scanner.rememberCameraAccessRequest { ok ->
        access = scanner.cameraAccess()
        refused = !ok
    }
    // The permission may be granted in Settings while we're away.
    LifecycleResumeEffect(scanner) {
        access = scanner.cameraAccess()
        onPauseOrDispose { }
    }
    val denied = refused || access == CameraAccess.Denied
    val spacing = DeckTheme.spacing
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = DeckTheme.sizes.contentMaxWidth).fillMaxWidth().padding(spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            DeckText(stringResource(Res.string.qr_scan_title), style = DeckTheme.typography.heading)
            if (access == CameraAccess.Granted) {
                val description = stringResource(Res.string.qr_scan_preview)
                scanner.CameraPreview(
                    onText = { text ->
                        if (parsePairingLink(text) != null) onLink(text) else notMobiDeck = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(DeckTheme.shapes.large)
                        .border(DeckTheme.sizes.focusRingWidth, DeckTheme.colors.accent, DeckTheme.shapes.large)
                        .semantics { contentDescription = description },
                )
                DeckText(
                    stringResource(if (notMobiDeck) Res.string.qr_scan_not_mobideck else Res.string.qr_scan_hint),
                    color = if (notMobiDeck) DeckTheme.colors.warning else DeckTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            } else {
                DeckText(
                    stringResource(if (denied) Res.string.qr_scan_permission_denied else Res.string.qr_scan_permission),
                    color = DeckTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                if (denied) {
                    DeckButton(stringResource(Res.string.qr_scan_open_settings), onClick = scanner::openAppSettings)
                } else {
                    DeckButton(stringResource(Res.string.qr_scan_allow), onClick = requestCamera)
                }
            }
            DeckButton(stringResource(Res.string.remote_cancel), onClick = onCancel, variant = DeckButtonVariant.Ghost)
        }
    }
}
