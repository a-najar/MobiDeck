package dev.youdroid.mobideck.ui.remote

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.youdroid.mobideck.di.AppContainer
import dev.youdroid.mobideck.di.appContainer
import dev.youdroid.mobideck.domain.remote.ClipboardRequest
import dev.youdroid.mobideck.domain.remote.ClipboardStatus
import dev.youdroid.mobideck.domain.remote.Computer
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.domain.remote.RelayTransfer
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** One "Copy from [fromName] → paste on [toName]" row, with the latest result for that pair. */
data class ClipboardRoute(
    val fromServerId: String,
    val fromName: String,
    val toServerId: String,
    val toName: String,
    val status: ClipboardStatus? = null,
)

data class RelayUiState(
    /** Every ordered pair of connected relay computers. Empty with fewer than two. */
    val routes: List<ClipboardRoute> = emptyList(),
    val transfers: List<RelayTransfer> = emptyList(),
) {
    val running: List<RelayTransfer> get() = transfers.filter { it.isRunning }
    val isTransferring: Boolean get() = transfers.any { it.isRunning }
}

/** Intents of the clipboard panel and the transfer banner. */
@Immutable
class RelayActions(
    val onCopy: (ClipboardRoute) -> Unit,
    val onCancelTransfer: (String) -> Unit,
) {
    companion object {
        val None = RelayActions({}, {})
    }
}

/** Clipboard panel and transfers (protocol v1.6). The phone routes; nothing moves unless the user presses. */
class RelayViewModel(connections: ComputerConnections, private val relay: ComputerRelay) : ViewModel() {

    val state: StateFlow<RelayUiState> =
        combine(connections.computers, relay.transfers, relay.clipboardRequests) { computers, transfers, clips ->
            RelayUiState(routes = clipboardRoutes(computers, clips), transfers = transfers)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), RelayUiState())

    fun onCopy(route: ClipboardRoute) = relay.requestClipboard(route.fromServerId, route.toServerId)

    fun onCancelTransfer(transferId: String) = relay.cancelTransfer(transferId)

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        /** Uses the process-wide container (Android: the Application; iOS: `IosAppContainer`). */
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { create(appContainer()) }
        }

        /** For hosts that hold their [AppContainer] explicitly. */
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { create(container) }
        }

        private fun create(container: AppContainer) = RelayViewModel(container.connections, container.relay)
    }
}

/** A → B for every two different connected computers that advertise `relay`, in tab order. */
internal fun clipboardRoutes(computers: List<Computer>, requests: List<ClipboardRequest>): List<ClipboardRoute> {
    val relayComputers = computers.filter { it.canRelay && it.serverId != null }
    return relayComputers.flatMap { from ->
        relayComputers.filter { it.serverId != from.serverId }.map { to ->
            val fromId = checkNotNull(from.serverId)
            val toId = checkNotNull(to.serverId)
            ClipboardRoute(
                fromServerId = fromId,
                fromName = from.name,
                toServerId = toId,
                toName = to.name,
                status = requests.firstOrNull { it.fromServerId == fromId && it.toServerId == toId }?.status,
            )
        }
    }
}
