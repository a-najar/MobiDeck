package dev.youdroid.mobideck.platform.deeplink

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/**
 * Hands each link waiting in [inbox] to [onLink] (e.g. `RemoteDeckViewModel::onPairingLink`) once,
 * then marks it consumed. Put it next to the screen that shows the pairing confirmation.
 */
@Composable
fun PendingDeepLinkEffect(inbox: DeepLinkInbox, onLink: (String) -> Unit) {
    val pending by inbox.pending.collectAsState()
    val currentOnLink by rememberUpdatedState(onLink)
    LaunchedEffect(pending) {
        val link = pending ?: return@LaunchedEffect
        currentOnLink(link)
        inbox.consume(link)
    }
}
