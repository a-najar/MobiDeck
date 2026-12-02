package dev.youdroid.mobideck

import android.content.Intent

private const val PAIRING_LINK_PREFIX = "mobideck://pair?"
private const val MAX_LINK_LENGTH = 2048

/**
 * The pairing-link text of a launch intent, or null. Only `ACTION_VIEW` with a `mobideck://pair?…`
 * data URI qualifies; extras are never read and nothing is forwarded. A launch from Recents
 * replays the original intent, whose code is long gone, so it is ignored. The full, strict
 * validation is `parsePairingLink` (domain), applied by the ViewModel.
 */
internal fun pairingLinkFromIntent(action: String?, data: String?, launchedFromHistory: Boolean): String? {
    if (action != Intent.ACTION_VIEW || launchedFromHistory || data == null) return null
    if (data.length > MAX_LINK_LENGTH || !data.startsWith(PAIRING_LINK_PREFIX)) return null
    return data
}
