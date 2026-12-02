package dev.youdroid.mobideck.platform.deeplink

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/**
 * Hands each link from [inbox] to [onLink] (e.g. `RemoteDeckViewModel::onPairingLink`) exactly once:
 * a link that arrived before this was composed (cold launch) on first composition, later ones as
 * they arrive. Put it next to the screen that shows the pairing confirmation.
 */
@Composable
fun PendingDeepLinkEffect(inbox: DeepLinkInbox, onLink: (String) -> Unit) {
    val currentOnLink by rememberUpdatedState(onLink)
    LaunchedEffect(inbox) { inbox.receiveEach { link -> currentOnLink(link) } }
}
