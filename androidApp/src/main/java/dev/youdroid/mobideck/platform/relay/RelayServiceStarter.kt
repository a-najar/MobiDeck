package dev.youdroid.mobideck.platform.relay

import android.content.Context
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** Starts [RelayTransferService] whenever a transfer begins; the service stops itself when idle. */
internal fun startRelayServiceOnTransfers(context: Context, relay: ComputerRelay, scope: CoroutineScope) {
    val appContext = context.applicationContext
    relay.transfers
        .map { transfers -> transfers.any { it.isRunning } }
        .distinctUntilChanged()
        .filter { it }
        .onEach { RelayTransferService.start(appContext) }
        .launchIn(scope)
}
