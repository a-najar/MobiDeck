package dev.youdroid.mobideck.desktop.server.firewall

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.windows.PowerShellErrors
import dev.youdroid.mobideck.desktop.server.windows.PowerShellRunner
import dev.youdroid.mobideck.desktop.server.windows.PowerShellScript
import dev.youdroid.mobideck.desktop.server.windows.ProcessResult

// Phase 7 WIN-PACKAGING: the Windows Defender Firewall rule a per-user install needs. An MSI under
// %LOCALAPPDATA% installs without admin rights, so it cannot add an inbound rule; Windows' own
// "allow access" prompt needs an administrator too, and a cancelled one leaves block rules behind.
// The app checks at first run (read-only, `firewall-status.ps1`) and, only when the user agrees,
// adds the rule with one elevated netsh.exe (`firewall-allow.ps1`, one UAC prompt). Settings can take
// it back (`firewall-remove.ps1`, phase 7 review), which an MSI uninstall cannot.

/**
 * [Firewall] through two constant PowerShell scripts over [runner]; the rule travels in the
 * environment (`MOBIDECK_FIREWALL_*`), never in the script text. Both calls start a process: run
 * them off the UI thread.
 */
class WindowsFirewall(
    private val runner: PowerShellRunner = PowerShellRunner(),
    private val statusTimeoutMs: Long = STATUS_TIMEOUT_MS,
    /** The UAC prompt waits for the user: long enough to read it. */
    private val allowTimeoutMs: Long = ALLOW_TIMEOUT_MS,
) : Firewall {
    override suspend fun status(rule: FirewallRule): FirewallStatus {
        val result = runner.run(STATUS_SCRIPT, env(rule), timeoutMs = statusTimeoutMs)
        if (!result.ok) return FirewallStatus.Unknown(failure("check", result))
        return parseStatus(lastLine(result.stdout), rule)
    }

    override suspend fun allow(rule: FirewallRule): FirewallChange {
        when (val before = status(rule)) {
            FirewallStatus.Allowed, is FirewallStatus.NotNeeded -> return FirewallChange.Added
            is FirewallStatus.Unknown -> if (before.reason == publicNetworkReason(rule)) return FirewallChange.Failed(before.reason)
            FirewallStatus.Missing -> Unit
        }
        val result = runner.run(ALLOW_SCRIPT, env(rule), timeoutMs = allowTimeoutMs)
        val answer = lastLine(result.stdout)
        return when {
            answer == "declined" -> FirewallChange.Declined
            answer == "added" && result.ok -> confirm(rule)
            answer.startsWith(FAILED_PREFIX) -> FirewallChange.Failed(couldNotAdd(answer.removePrefix(FAILED_PREFIX)))
            else -> FirewallChange.Failed(couldNotAdd(failure("change", result)))
        }
    }

    override suspend fun remove(rule: FirewallRule): FirewallRemoval {
        val result = runner.run(REMOVE_SCRIPT, env(rule), timeoutMs = allowTimeoutMs)
        val answer = lastLine(result.stdout)
        if (answer == "declined") return FirewallRemoval.Declined
        // netsh exits 1 when no rule matched (nothing to remove): the check after it decides.
        return when (val after = status(rule)) {
            FirewallStatus.Allowed -> FirewallRemoval.Failed(
                couldNotRemove(if (answer.startsWith(FAILED_PREFIX)) answer.removePrefix(FAILED_PREFIX) else STILL_ALLOWED),
            )
            is FirewallStatus.Unknown ->
                if (answer == "removed") FirewallRemoval.Removed else FirewallRemoval.Failed(couldNotRemove(after.reason))
            FirewallStatus.Missing, is FirewallStatus.NotNeeded -> FirewallRemoval.Removed
        }
    }

    /** netsh said yes; the rule only counts when the check agrees (a policy can still block the app). */
    private suspend fun confirm(rule: FirewallRule): FirewallChange = when (val after = status(rule)) {
        FirewallStatus.Allowed, is FirewallStatus.NotNeeded -> FirewallChange.Added
        is FirewallStatus.Unknown -> FirewallChange.Failed(after.reason)
        FirewallStatus.Missing -> FirewallChange.Failed(STILL_BLOCKED)
    }

    companion object {
        const val STATUS_TIMEOUT_MS = 20_000L
        const val ALLOW_TIMEOUT_MS = 5 * 60_000L

        val STATUS_SCRIPT: PowerShellScript by lazy { PowerShellScript.resource("firewall-status.ps1") }
        val ALLOW_SCRIPT: PowerShellScript by lazy { PowerShellScript.resource("firewall-allow.ps1") }
        val REMOVE_SCRIPT: PowerShellScript by lazy { PowerShellScript.resource("firewall-remove.ps1") }

        const val RULE_ENV = "MOBIDECK_FIREWALL_RULE"
        const val PORT_ENV = "MOBIDECK_FIREWALL_PORT"
        const val PROGRAM_ENV = "MOBIDECK_FIREWALL_PROGRAM"
        private const val FAILED_PREFIX = "failed:"

        const val FIREWALL_OFF = "Windows Defender Firewall is off"
        const val STILL_BLOCKED =
            "Windows added the rule, but MobiDeck is still blocked. Check Windows Security › Firewall & network protection › Allow an app through firewall."

        const val STILL_ALLOWED = "another rule still lets phones in (added by an administrator or a policy)"

        /** The scripts' input. Pure. */
        fun env(rule: FirewallRule): Map<String, String> = mapOf(
            RULE_ENV to rule.name,
            PORT_ENV to rule.tcpPort.toString(),
            PROGRAM_ENV to rule.program.orEmpty(),
        )

        /** `firewall-status.ps1`'s answer. Pure. */
        fun parseStatus(answer: String, rule: FirewallRule): FirewallStatus = when (answer) {
            "allowed" -> FirewallStatus.Allowed
            "missing", "blocked" -> FirewallStatus.Missing
            "off" -> FirewallStatus.NotNeeded(FIREWALL_OFF)
            "public" -> FirewallStatus.Unknown(publicNetworkReason(rule))
            else -> FirewallStatus.Unknown("Could not check Windows Defender Firewall (unexpected answer \"${answer.take(MAX_SHOWN)}\")")
        }

        /** The rule covers private and domain networks only; on a Public one phones still cannot connect. */
        fun publicNetworkReason(rule: FirewallRule): String =
            "This network is set to Public in Windows, so phones cannot reach ${rule.name.substringBefore(" (")}. " +
                "If it is your home or office network, set it to Private in Settings › Network & internet."

        /**
         * The packaged launcher ([executable] = `…\<appName>.exe`, the jpackage launcher that hosts the
         * JVM in-process) or null for a development run (`java.exe`), which gets no rule. Pure.
         */
        fun packagedProgram(executable: String?, channel: ReleaseChannel): String? {
            val path = executable?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val fileName = path.substringAfterLast('\\').substringAfterLast('/')
            return path.takeIf { fileName.equals("${channel.appName}.exe", ignoreCase = true) && WINDOWS_ABSOLUTE.containsMatchIn(path) && '"' !in path }
        }

        private fun lastLine(stdout: String): String = stdout.lineSequence().map(String::trim).lastOrNull { it.isNotEmpty() }.orEmpty()

        private fun failure(what: String, result: ProcessResult): String = when {
            result.notStarted -> "PowerShell could not be started to $what the firewall"
            result.timedOut -> "Windows took too long to $what the firewall"
            // Windows PowerShell 5.1 under -EncodedCommand writes errors as CLIXML.
            else -> PowerShellErrors.readable(result.stderr).lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() }?.take(MAX_SHOWN)
                ?: "Could not $what Windows Defender Firewall (exit ${result.exitCode})"
        }

        private fun couldNotAdd(detail: String) = "Could not add the firewall rule: $detail"

        private fun couldNotRemove(detail: String) = "Could not remove the firewall rule: $detail"

        private const val MAX_SHOWN = 200

        /** `C:\…` or a UNC path `\\server\…` (checked as text: the tests run on macOS). */
        private val WINDOWS_ABSOLUTE = Regex("""^([A-Za-z]:\\|\\\\)""")
    }
}

/**
 * The firewall for this app on [platformIsWindows]: [WindowsFirewall] for the packaged launcher, else
 * [NoFirewall] (macOS, and development runs on Windows, which run `java.exe`). Pure choice.
 */
fun firewallFor(platformIsWindows: Boolean, program: String?, windows: () -> Firewall = { WindowsFirewall() }): Firewall =
    if (platformIsWindows && program != null) windows() else NoFirewall
