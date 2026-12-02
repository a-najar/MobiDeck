package dev.youdroid.mobideck.domain.remote

import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** How pairing from a scanned [PairingLink] ended. */
sealed interface PairingLinkResult {
    /** Connected to the desktop the link names; its token is stored. */
    data object Paired : PairingLinkResult

    /** The desktop refused the code (wrong / rotated / too many tries). */
    data class Refused(val problem: PairingProblem) : PairingLinkResult

    /** A different desktop answered (`welcome.serverId` ≠ the link's id): dropped, no token kept. */
    data object ServerMismatch : PairingLinkResult

    /** None of the link's addresses answered. */
    data object Unreachable : PairingLinkResult

    data class Failed(val failure: ConnectionFailure) : PairingLinkResult

    /** v1.6: three computers are already connected; one must be disconnected first. */
    data object TooManyComputers : PairingLinkResult
}

/**
 * Pairs with the desktop of a scanned QR link — only ever run after the user confirmed it.
 *
 * - Tries [PairingLink.endpoints] in order; an unreachable address moves on to the next one.
 * - Connects WITHOUT the link's server id, so a forged link can't make us send the token we keep
 *   for that id to some other address (tokens are looked up by server id first).
 * - After `welcome`, the answering desktop must have the link's server id. Otherwise we
 *   disconnect, and if we sent the link's code (i.e. just got a token) we forget that token.
 */
class PairingLinkFlow(
    private val remote: DeckRemote,
    private val store: PairingStore,
    private val stepTimeoutMs: Long = STEP_TIMEOUT_MS,
) {
    suspend fun pair(link: PairingLink): PairingLinkResult {
        for (endpoint in link.endpoints) {
            val result = tryEndpoint(endpoint.copy(serverId = null), link) ?: continue
            return result
        }
        remote.disconnect()
        return PairingLinkResult.Unreachable
    }

    /** Null when this address can't be reached (try the next one). */
    private suspend fun tryEndpoint(endpoint: DesktopEndpoint, link: PairingLink): PairingLinkResult? {
        remote.disconnect()
        remote.connect(endpoint)
        var settled = awaitSettled(endpoint, after = ConnectionState.Idle) ?: return null
        var sentCode = false
        if (settled is ConnectionState.NeedsPairing) {
            val before = remote.state.value
            remote.pair(link.code)
            sentCode = true
            settled = awaitSettled(endpoint, after = before) ?: return null
        }
        return when (settled) {
            is ConnectionState.Connected, is ConnectionState.Reconnecting -> verify(settled, link, sentCode)
            is ConnectionState.NeedsPairing -> {
                remote.disconnect()
                PairingLinkResult.Refused(settled.problem ?: PairingProblem.WrongCode)
            }
            is ConnectionState.Failed ->
                if (settled.failure == ConnectionFailure.Unreachable) null else PairingLinkResult.Failed(settled.failure)
            else -> null
        }
    }

    private fun verify(state: ConnectionState, link: PairingLink, sentCode: Boolean): PairingLinkResult {
        val answered = state.endpointOrNull() ?: return PairingLinkResult.Unreachable
        if (answered.serverId.equals(link.serverId, ignoreCase = true)) return PairingLinkResult.Paired
        remote.disconnect()
        if (sentCode) store.forget(answered)
        return PairingLinkResult.ServerMismatch
    }

    /** Waits (bounded) for the first state after [after] that ends a step for [endpoint]. */
    private suspend fun awaitSettled(endpoint: DesktopEndpoint, after: ConnectionState): ConnectionState? =
        withTimeoutOrNull(stepTimeoutMs) {
            remote.state
                .dropWhile { it == after }
                .first { it.isSettled() && it.endpointOrNull()?.sameAddress(endpoint) == true }
        }

    private fun ConnectionState.isSettled(): Boolean = when (this) {
        is ConnectionState.Connected, is ConnectionState.Reconnecting,
        is ConnectionState.NeedsPairing, is ConnectionState.Failed -> true
        ConnectionState.Idle, is ConnectionState.Connecting -> false
    }

    private fun ConnectionState.endpointOrNull(): DesktopEndpoint? = when (this) {
        is ConnectionState.Connected -> endpoint
        is ConnectionState.Reconnecting -> endpoint
        is ConnectionState.NeedsPairing -> endpoint
        is ConnectionState.Failed -> endpoint
        is ConnectionState.Connecting -> endpoint
        ConnectionState.Idle -> null
    }

    private fun DesktopEndpoint.sameAddress(other: DesktopEndpoint): Boolean =
        host.equals(other.host, ignoreCase = true) && port == other.port

    companion object {
        /** Per step (connect, then pair): long enough for a slow LAN, short enough to try the next host. */
        const val STEP_TIMEOUT_MS = 10_000L
    }
}
