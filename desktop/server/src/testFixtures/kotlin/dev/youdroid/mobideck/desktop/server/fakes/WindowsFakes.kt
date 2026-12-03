package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.firewall.Firewall
import dev.youdroid.mobideck.desktop.server.firewall.FirewallChange
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRule
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus
import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.windows.PowerShellScript
import dev.youdroid.mobideck.desktop.server.windows.ProcessRequest
import dev.youdroid.mobideck.desktop.server.windows.ProcessResult
import dev.youdroid.mobideck.desktop.server.windows.WindowsProcess

// Phase 7 fakes (Windows edges, firewall). FOUNDATION's section first; each agent appends its own
// under a `// ---- <AGENT> ----` header.

/**
 * Dry-run [WindowsProcess]: starts nothing, records every request and answers from a script. Answers
 * are matched in order: a [PowerShellScript] (the decoded `-EncodedCommand` equals its source), then
 * an executable name (`netsh.exe`, `reg.exe`), then [fallback]. Queued answers are used once each;
 * the last one for a key repeats.
 */
class ScriptedWindowsProcess(var fallback: ProcessResult = ProcessResult.succeeded()) : WindowsProcess {
    private val byScript = mutableMapOf<String, ArrayDeque<ProcessResult>>()
    private val byFile = mutableMapOf<String, ArrayDeque<ProcessResult>>()

    /** Every request, in order. */
    val requests = mutableListOf<ProcessRequest>()

    val commands: List<Command> get() = requests.map { it.command }

    /** The decoded PowerShell script of each PowerShell request (others skipped), in order. */
    val scripts: List<String> get() = commands.mapNotNull(PowerShell::scriptOf)

    fun answer(script: PowerShellScript, vararg results: ProcessResult) = apply {
        byScript.getOrPut(script.source) { ArrayDeque() }.addAll(results)
    }

    fun answer(executable: String, vararg results: ProcessResult) = apply {
        byFile.getOrPut(executable.lowercase()) { ArrayDeque() }.addAll(results)
    }

    override suspend fun run(request: ProcessRequest): ProcessResult {
        requests += request
        val queue = PowerShell.scriptOf(request.command)?.let(byScript::get) ?: byFile[request.command.file.lowercase()]
        return queue?.next() ?: fallback
    }

    private fun ArrayDeque<ProcessResult>.next(): ProcessResult? = if (size > 1) removeFirst() else firstOrNull()
}

/**
 * In-memory [Firewall]: [status] answers [current]; [allow] answers [onAllow] (and, when that is
 * [FirewallChange.Added], [current] becomes Allowed). Records the rules it was asked about.
 */
class FakeFirewall(
    var current: FirewallStatus = FirewallStatus.Missing,
    var onAllow: FirewallChange = FirewallChange.Added,
) : Firewall {
    val checked = mutableListOf<FirewallRule>()
    val allowed = mutableListOf<FirewallRule>()

    override suspend fun status(rule: FirewallRule): FirewallStatus {
        checked += rule
        return current
    }

    override suspend fun allow(rule: FirewallRule): FirewallChange {
        allowed += rule
        if (onAllow == FirewallChange.Added) current = FirewallStatus.Allowed
        return onAllow
    }
}
// ---- FOUNDATION end ----
