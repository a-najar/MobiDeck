package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.firewall.Firewall
import dev.youdroid.mobideck.desktop.server.firewall.FirewallChange
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRemoval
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
 * [FirewallChange.Added], [current] becomes Allowed); [remove] answers [onRemove] (and, when that is
 * [FirewallRemoval.Removed], [current] becomes Missing). Records the rules it was asked about.
 */
class FakeFirewall(
    var current: FirewallStatus = FirewallStatus.Missing,
    var onAllow: FirewallChange = FirewallChange.Added,
    var onRemove: FirewallRemoval = FirewallRemoval.Removed,
) : Firewall {
    val checked = mutableListOf<FirewallRule>()
    val allowed = mutableListOf<FirewallRule>()
    val removed = mutableListOf<FirewallRule>()

    override suspend fun status(rule: FirewallRule): FirewallStatus {
        checked += rule
        return current
    }

    override suspend fun allow(rule: FirewallRule): FirewallChange {
        allowed += rule
        if (onAllow == FirewallChange.Added) current = FirewallStatus.Allowed
        return onAllow
    }

    override suspend fun remove(rule: FirewallRule): FirewallRemoval {
        removed += rule
        if (onRemove == FirewallRemoval.Removed) current = FirewallStatus.Missing
        return onRemove
    }
}
// ---- FOUNDATION end ----

// ---- WIN-PACKAGING ----

/**
 * The command line one argv entry becomes on Windows and what the child reads back: Java's
 * `ProcessBuilder` quoting (an entry with a space or tab, not already quoted, is wrapped in `"…"`,
 * and a trailing `\` gets one more), then the MSVC runtime's parsing of that token. Pure; lets macOS
 * tests check that an argument survives the trip byte for byte.
 */
object WindowsCommandLine {
    /** Java's `ProcessImpl.createCommandLine` for one entry (an `.exe`). */
    fun quoted(arg: String): String {
        if (arg.isEmpty()) return "\"\""
        val alreadyQuoted = arg.length > 1 && arg.startsWith('"') && arg.endsWith('"')
        if (alreadyQuoted || (' ' !in arg && '\t' !in arg)) return arg
        return "\"" + arg + (if (arg.endsWith('\\')) "\\" else "") + "\""
    }

    /** The MSVC / `CommandLineToArgvW` rules for one token (backslashes before `"`, `\"`, quoting). */
    fun parse(token: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < token.length) {
            var backslashes = 0
            while (i < token.length && token[i] == '\\') {
                backslashes++
                i++
            }
            if (i < token.length && token[i] == '"') {
                out.append("\\".repeat(backslashes / 2))
                if (backslashes % 2 == 1) out.append('"') // else: a quote that opens / closes quoting
                i++
            } else {
                out.append("\\".repeat(backslashes))
                if (i < token.length) out.append(token[i++])
            }
        }
        return out.toString()
    }

    /** What the child process sees for [arg]. */
    fun roundTrip(arg: String): String = parse(quoted(arg))
}

/**
 * An in-memory `reg.exe` (`query` / `add` / `delete` of one value, `/v <name>`): a [WindowsProcess]
 * that keeps values in [values] (key, lower case → name → value) and answers like reg.exe (exit 0 / 1,
 * the query's `    <name>    <type>    <data>` line). Arguments go through
 * [WindowsCommandLine.roundTrip], as on Windows. Anything but reg.exe answers
 * [ProcessResult.NOT_STARTED]; [failNext] fails the next add / delete with that stderr.
 */
class FakeRegistry : WindowsProcess {
    data class Value(val type: String, val data: String)

    val values = mutableMapOf<String, MutableMap<String, Value>>()
    val requests = mutableListOf<ProcessRequest>()
    var failNext: String? = null

    fun put(key: String, name: String, data: String, type: String = "REG_SZ") = apply {
        values.getOrPut(key.lowercase()) { mutableMapOf() }[name] = Value(type, data)
    }

    fun get(key: String, name: String): Value? = values[key.lowercase()]?.get(name)

    override suspend fun run(request: ProcessRequest): ProcessResult {
        requests += request
        val command = request.command
        if (!command.file.equals("reg.exe", ignoreCase = true)) return ProcessResult.NOT_STARTED
        val args = command.args.map(WindowsCommandLine::roundTrip)
        val syntax = ProcessResult.failed(1, "ERROR: Invalid syntax.")
        val key = args.getOrNull(1) ?: return syntax
        val name = args.indexOf("/v").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) } ?: return syntax
        val missing = ProcessResult.failed(1, "ERROR: The system was unable to find the specified registry key or value.")
        val done = ProcessResult.succeeded("The operation completed successfully.\r\n")
        return when (args[0]) {
            "query" -> get(key, name)?.let { ProcessResult.succeeded("\r\n$key\r\n    $name    ${it.type}    ${it.data}\r\n\r\n") } ?: missing
            "add" -> failNext?.let(::failOnce) ?: run {
                put(key, name, args[args.indexOf("/d") + 1], args.getOrNull(args.indexOf("/t") + 1) ?: "REG_SZ")
                done
            }
            "delete" -> failNext?.let(::failOnce) ?: (values[key.lowercase()]?.remove(name)?.let { done } ?: missing)
            else -> syntax
        }
    }

    private fun failOnce(stderr: String): ProcessResult {
        failNext = null
        return ProcessResult.failed(1, stderr)
    }
}
// ---- WIN-PACKAGING end ----
