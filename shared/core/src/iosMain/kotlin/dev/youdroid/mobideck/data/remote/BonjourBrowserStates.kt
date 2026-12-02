package dev.youdroid.mobideck.data.remote

import platform.Network.nw_browser_state_cancelled
import platform.Network.nw_browser_state_failed
import platform.Network.nw_browser_state_ready
import platform.Network.nw_browser_state_waiting
import platform.Network.nw_error_domain_dns

/** `kDNSServiceErr_PolicyDenied`: the user turned Local Network off for this app (iOS 14+). */
internal const val DNS_SERVICE_ERR_POLICY_DENIED = -65570

/** `kDNSServiceErr_NoAuth`: reported instead of PolicyDenied by some iOS versions for the same refusal. */
internal const val DNS_SERVICE_ERR_NO_AUTH = -65555

/** The `nw_browser_state_t` values the discovery reacts to; everything else is [Other]. */
internal enum class BrowserPhase { Ready, Waiting, Failed, Cancelled, Other }

/** What the browse does after a browser state change. */
internal enum class BrowserReaction {
    /** Browsing works: publish what was found so far (clears an earlier denial). */
    PublishResults,

    /** Local network refused; the browser keeps waiting and recovers by itself once allowed. */
    PublishDenied,

    /** Local network refused and the browser gave up: publish the denial, then end the browse. */
    PublishDeniedThenStop,

    /** The browser gave up for another reason: end the browse ("nothing found"; manual entry still works). */
    Stop,

    /** Nothing to tell the user (setting up, waiting for Wi-Fi, cancelled by us). */
    Ignore,
}

internal fun browserPhase(state: UInt): BrowserPhase = when (state) {
    nw_browser_state_ready -> BrowserPhase.Ready
    nw_browser_state_waiting -> BrowserPhase.Waiting
    nw_browser_state_failed -> BrowserPhase.Failed
    nw_browser_state_cancelled -> BrowserPhase.Cancelled
    else -> BrowserPhase.Other
}

/** The DNS-SD error code of an `nw_error_t` (domain + code), or null for a non-DNS error. */
internal fun dnsErrorCode(errorDomain: UInt, errorCode: Int): Int? = errorCode.takeIf { errorDomain == nw_error_domain_dns }

/** True for the DNS-SD errors iOS reports when the Local Network permission is refused. */
internal fun isLocalNetworkDenial(dnsErrorCode: Int?): Boolean =
    dnsErrorCode == DNS_SERVICE_ERR_POLICY_DENIED || dnsErrorCode == DNS_SERVICE_ERR_NO_AUTH

/** Pure: a browser state plus its DNS-SD error (null when there is none) → what the browse does. */
internal fun browserReaction(phase: BrowserPhase, dnsErrorCode: Int?): BrowserReaction {
    val denied = isLocalNetworkDenial(dnsErrorCode)
    return when (phase) {
        BrowserPhase.Ready -> BrowserReaction.PublishResults
        BrowserPhase.Waiting -> if (denied) BrowserReaction.PublishDenied else BrowserReaction.Ignore
        BrowserPhase.Failed -> if (denied) BrowserReaction.PublishDeniedThenStop else BrowserReaction.Stop
        BrowserPhase.Cancelled, BrowserPhase.Other -> BrowserReaction.Ignore
    }
}
