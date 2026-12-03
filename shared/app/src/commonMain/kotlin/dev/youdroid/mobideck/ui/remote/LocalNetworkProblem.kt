package dev.youdroid.mobideck.ui.remote

/** Why the app can't reach the local network yet; each one shows the local-network explainer. */
internal enum class LocalNetworkProblem {
    /** The permission was never asked (Android 17+): explain, then ask. */
    NotAsked,

    /** The user refused the permission prompt (Android): ask again or open Settings. */
    Denied,

    /** The OS refuses access although no prompt is pending (iOS Local Network switch off): only Settings fixes it. */
    BlockedBySystem,
}

/**
 * Pure: the permission answer ([granted], [denied] = refused at the last prompt) and the discovery
 * state ([blockedBySystem] = [RemoteDeckUiState.localNetworkBlocked]) → the problem to explain, or
 * null when the deck can go ahead.
 */
internal fun localNetworkProblem(
    granted: Boolean,
    denied: Boolean,
    blockedBySystem: Boolean,
    /**
     * A `mobideck://pair` link waits for confirmation. Its "Pair with this computer?" screen comes
     * first and asks for the permission when the user taps Pair ([PairAfterPermission]); before this,
     * a link that cold-started the app on Android 17 landed on the explainer and the prompt never showed.
     */
    pairingLinkPending: Boolean = false,
): LocalNetworkProblem? = when {
    blockedBySystem -> LocalNetworkProblem.BlockedBySystem
    granted -> null
    denied -> LocalNetworkProblem.Denied
    pairingLinkPending -> null
    else -> LocalNetworkProblem.NotAsked
}

/**
 * "Pair" on a pairing link while the local-network permission is not granted (Android 17+): ask for
 * it first, and pair once it is granted. Granted already (older Android, iOS): pair at once, as before.
 */
internal class PairAfterPermission {
    private var waiting = false

    /** The user tapped Pair. */
    fun onConfirm(granted: Boolean, request: () -> Unit, confirm: () -> Unit) {
        if (granted) return confirm()
        waiting = true
        request()
    }

    /** The permission prompt answered; [ready] (start networking) runs before [confirm]. */
    fun onPermissionResult(granted: Boolean, ready: () -> Unit, confirm: () -> Unit) {
        val pair = waiting && granted
        waiting = false
        if (!pair) return
        ready()
        confirm()
    }
}
