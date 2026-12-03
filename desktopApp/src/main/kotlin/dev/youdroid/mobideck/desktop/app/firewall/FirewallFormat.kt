package dev.youdroid.mobideck.desktop.app.firewall

import dev.youdroid.mobideck.desktop.server.firewall.FirewallChange
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRule
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus

// Pure texts of the firewall prompt and the Settings row (phase 7 WIN-PACKAGING).

/** "MobiDeck Beta (TCP 7711)" → "MobiDeck Beta". */
internal fun appNameOf(rule: FirewallRule): String = rule.name.substringBefore(" (")

const val FIREWALL_PROMPT_TITLE = "Let phones on this network connect"
const val FIREWALL_ALLOW = "Allow phones on this network"
const val FIREWALL_NOT_NOW = "Not now"

/** The first-run prompt's text. */
fun firewallPromptText(rule: FirewallRule): String =
    "Windows Defender Firewall keeps phones from reaching ${appNameOf(rule)} on port ${rule.tcpPort}, so they can neither find " +
        "nor connect to this computer. Allowing them adds one firewall rule for this app; Windows asks for an administrator's OK."

/** The outcome of "Allow phones on this network". */
fun allowOutcome(change: FirewallChange, rule: FirewallRule): FirewallMessage = when (change) {
    FirewallChange.Added -> FirewallMessage("Phones on this network can now reach ${appNameOf(rule)}.", FirewallTone.Success)
    FirewallChange.Declined -> FirewallMessage(
        "Windows did not change the firewall. You can allow phones later in Settings › Phones on this network.",
        FirewallTone.Info,
    )
    is FirewallChange.Failed -> FirewallMessage(change.message, FirewallTone.Error)
}

const val FIREWALL_ROW_TITLE = "Phones on this network"

/** The Settings row's description for [state]. */
fun firewallRowText(state: FirewallUiState): String {
    val rule = state.rule ?: return ""
    return when (val status = state.status) {
        null -> "Checking Windows Defender Firewall…"
        FirewallStatus.Allowed -> "Windows Defender Firewall lets phones reach ${appNameOf(rule)} on port ${rule.tcpPort}."
        FirewallStatus.Missing -> "Windows Defender Firewall blocks phones from reaching ${appNameOf(rule)} on port ${rule.tcpPort}."
        is FirewallStatus.Unknown -> status.reason
        is FirewallStatus.NotNeeded -> status.reason
    }
}
