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
internal fun localNetworkProblem(granted: Boolean, denied: Boolean, blockedBySystem: Boolean): LocalNetworkProblem? = when {
    blockedBySystem -> LocalNetworkProblem.BlockedBySystem
    granted -> null
    denied -> LocalNetworkProblem.Denied
    else -> LocalNetworkProblem.NotAsked
}
