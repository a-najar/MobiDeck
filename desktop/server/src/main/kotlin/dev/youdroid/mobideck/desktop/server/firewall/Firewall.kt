package dev.youdroid.mobideck.desktop.server.firewall

import dev.youdroid.mobideck.desktop.server.ReleaseChannel

// Phase 7 FOUNDATION: the OS firewall as far as the companion needs it. On Windows a per-user (MSI
// under %LOCALAPPDATA%) app gets no inbound rule from its installer, so phones cannot reach the
// server port nor see the mDNS answers until a rule exists. The app checks at first run (read-only,
// no elevation) and adds the rule only when the user agrees (one UAC prompt). WIN-PACKAGING
// implements it for Windows (`netsh advfirewall` / `Get-NetFirewallRule` through `WindowsProcess`);
// macOS needs none (the application firewall prompts by itself), hence [NoFirewall].

/** The inbound rule the companion needs. */
data class FirewallRule(
    /** Shown in Windows Defender Firewall; unique per channel so beta and stable never share one. */
    val name: String,
    /** The WebSocket server port (TCP). */
    val tcpPort: Int,
    /** mDNS answers (UDP 5353) unless empty. */
    val udpPorts: List<Int> = listOf(MDNS_PORT),
    /** The executable the rule is limited to (the packaged launcher); null = any program. */
    val program: String? = null,
) {
    companion object {
        const val MDNS_PORT = 5353

        /** `MobiDeck Beta (TCP 7711)`: one rule per channel and port. */
        fun forChannel(channel: ReleaseChannel, port: Int, program: String? = null) =
            FirewallRule(name = "${channel.appName} (TCP $port)", tcpPort = port, program = program)
    }
}

/** What the first-run check found. */
sealed interface FirewallStatus {
    /** A rule lets phones in; nothing to ask. */
    data object Allowed : FirewallStatus

    /** No rule (or a blocking one): offer "Allow phones on this network" (needs elevation). */
    data object Missing : FirewallStatus

    /** Nothing to do on this system ([reason] for logs; macOS, the firewall off, a dev run). */
    data class NotNeeded(val reason: String) : FirewallStatus

    /** The check itself failed; the app does not nag, it shows [reason] in Settings. */
    data class Unknown(val reason: String) : FirewallStatus
}

/** The outcome of [Firewall.allow]. */
sealed interface FirewallChange {
    data object Added : FirewallChange

    /** The user cancelled the elevation prompt (UAC "No"): not an error; ask again only from Settings. */
    data object Declined : FirewallChange

    /** [message] is user-facing. */
    data class Failed(val message: String) : FirewallChange
}

/** The outcome of [Firewall.remove] (phase 7 review: the change "Allow" made can be taken back). */
sealed interface FirewallRemoval {
    data object Removed : FirewallRemoval

    /** The user cancelled the elevation prompt (UAC "No"). */
    data object Declined : FirewallRemoval

    /** [message] is user-facing. */
    data class Failed(val message: String) : FirewallRemoval
}

/** OS edge. Every call may start a process: run them off the UI thread. */
interface Firewall {
    /** Read-only, never elevates. */
    suspend fun status(rule: FirewallRule): FirewallStatus

    /** Adds [rule] (elevated). Call only after the user agreed; idempotent (an existing rule counts as [FirewallChange.Added]). */
    suspend fun allow(rule: FirewallRule): FirewallChange

    /**
     * Takes back what [allow] changed (elevated): [rule] and, for a program rule, every inbound rule of
     * that program. Call only after the user asked; idempotent (nothing to remove counts as Removed).
     * An MSI uninstall cannot do this (the rule is not the installer's), so it is also the step before
     * uninstalling.
     */
    suspend fun remove(rule: FirewallRule): FirewallRemoval
}

/** No firewall rule needed (macOS, tests, unsupported systems). */
object NoFirewall : Firewall {
    private const val REASON = "No firewall rule is needed on this system"

    override suspend fun status(rule: FirewallRule): FirewallStatus = FirewallStatus.NotNeeded(REASON)

    override suspend fun allow(rule: FirewallRule): FirewallChange = FirewallChange.Failed(REASON)

    override suspend fun remove(rule: FirewallRule): FirewallRemoval = FirewallRemoval.Removed
}
