package dev.youdroid.mobideck.desktop.server.firewall

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.fakes.FakeFirewall
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedWindowsProcess
import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.windows.PowerShellRunner
import dev.youdroid.mobideck.desktop.server.windows.ProcessResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** Phase 7 WIN-PACKAGING: [WindowsFirewall] over [ScriptedWindowsProcess]; nothing runs netsh or elevates. */
class WindowsFirewallTest {
    private val program = """C:\Users\me\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe"""
    private val rule = FirewallRule.forChannel(ReleaseChannel.Beta, 7711, program)
    private val process = ScriptedWindowsProcess(fallback = ProcessResult.failed(1, "unexpected"))
    private val firewall = WindowsFirewall(PowerShellRunner(process))

    private fun status(vararg answers: String) = process.answer(WindowsFirewall.STATUS_SCRIPT, *answers.map { ProcessResult.succeeded("$it\r\n") }.toTypedArray())

    private fun allowAnswers(vararg results: ProcessResult) = process.answer(WindowsFirewall.ALLOW_SCRIPT, *results)

    @Test
    fun `status runs the read-only script with the rule in the environment, never elevated`() = runTest {
        status("allowed")
        assertEquals(FirewallStatus.Allowed, firewall.status(rule))
        val command = process.commands.single()
        assertEquals(PowerShell.EXECUTABLE, command.file)
        assertEquals(WindowsFirewall.STATUS_SCRIPT.source, PowerShell.scriptOf(command))
        assertFalse(PowerShell.isSta(command))
        assertEquals(
            mapOf(
                "MOBIDECK_FIREWALL_RULE" to "MobiDeck Beta (TCP 7711)",
                "MOBIDECK_FIREWALL_PORT" to "7711",
                "MOBIDECK_FIREWALL_PROGRAM" to program,
            ),
            command.env,
        )
        // The values never reach the script text: it is the constant resource, whatever the rule.
        assertEquals(WindowsFirewall.STATUS_SCRIPT.source, process.scripts.single())
        assertFalse("RunAs" in WindowsFirewall.STATUS_SCRIPT.source || "netsh" in WindowsFirewall.STATUS_SCRIPT.source)
        assertEquals(WindowsFirewall.STATUS_TIMEOUT_MS, process.requests.single().timeoutMs)
    }

    @Test
    fun `each answer of the status script maps to a status`() {
        assertEquals(FirewallStatus.Allowed, WindowsFirewall.parseStatus("allowed", rule))
        assertEquals(FirewallStatus.Missing, WindowsFirewall.parseStatus("missing", rule))
        assertEquals(FirewallStatus.Missing, WindowsFirewall.parseStatus("blocked", rule))
        assertEquals(FirewallStatus.NotNeeded(WindowsFirewall.FIREWALL_OFF), WindowsFirewall.parseStatus("off", rule))
        val public = assertIs<FirewallStatus.Unknown>(WindowsFirewall.parseStatus("public", rule))
        assertTrue("Public" in public.reason && "MobiDeck Beta" in public.reason && "Private" in public.reason, public.reason)
        assertIs<FirewallStatus.Unknown>(WindowsFirewall.parseStatus("??", rule))
    }

    @Test
    fun `the last non-blank line is the answer (PowerShell may print warnings first)`() = runTest {
        process.answer(WindowsFirewall.STATUS_SCRIPT, ProcessResult.succeeded("WARNING: something\r\nmissing\r\n\r\n"))
        assertEquals(FirewallStatus.Missing, firewall.status(rule))
    }

    @Test
    fun `a failed check is Unknown with a readable reason, never Missing (no nagging)`() = runTest {
        process.answer(WindowsFirewall.STATUS_SCRIPT, ProcessResult.failed(1, "Get-NetFirewallProfile : Access is denied.\r\nmore"))
        assertEquals(FirewallStatus.Unknown("Get-NetFirewallProfile : Access is denied."), firewall.status(rule))

        val notStarted = WindowsFirewall(PowerShellRunner(ScriptedWindowsProcess(ProcessResult.NOT_STARTED)))
        assertIs<FirewallStatus.Unknown>(notStarted.status(rule))
        val timedOut = WindowsFirewall(PowerShellRunner(ScriptedWindowsProcess(ProcessResult(exitCode = null, timedOut = true))))
        assertEquals(FirewallStatus.Unknown("Windows took too long to check the firewall"), timedOut.status(rule))
    }

    @Test
    fun `allow when the rule exists already elevates nothing`() = runTest {
        status("allowed")
        assertEquals(FirewallChange.Added, firewall.allow(rule))
        assertEquals(listOf(WindowsFirewall.STATUS_SCRIPT.source), process.scripts)
    }

    @Test
    fun `allow with the firewall off elevates nothing`() = runTest {
        status("off")
        assertEquals(FirewallChange.Added, firewall.allow(rule))
        assertEquals(1, process.requests.size)
    }

    @Test
    fun `allow runs the elevating script once, then confirms with a second check`() = runTest {
        status("missing", "allowed")
        allowAnswers(ProcessResult.succeeded("added\r\n"))
        assertEquals(FirewallChange.Added, firewall.allow(rule))
        assertEquals(
            listOf(WindowsFirewall.STATUS_SCRIPT.source, WindowsFirewall.ALLOW_SCRIPT.source, WindowsFirewall.STATUS_SCRIPT.source),
            process.scripts,
        )
        val allow = process.requests[1]
        assertEquals(WindowsFirewall.env(rule), allow.command.env)
        assertEquals(WindowsFirewall.ALLOW_TIMEOUT_MS, allow.timeoutMs) // the UAC prompt waits for the user
    }

    @Test
    fun `UAC No is Declined, not an error`() = runTest {
        status("missing")
        allowAnswers(ProcessResult.succeeded("declined\r\n"))
        assertSame(FirewallChange.Declined, firewall.allow(rule))
        assertEquals(2, process.requests.size) // no confirming check
    }

    @Test
    fun `a refused change is Failed with the script's message`() = runTest {
        status("missing")
        allowAnswers(ProcessResult(exitCode = 1, stdout = "failed:netsh exited with 1\r\n"))
        assertEquals(FirewallChange.Failed("Could not add the firewall rule: netsh exited with 1"), firewall.allow(rule))
    }

    @Test
    fun `an allow script that dies without an answer is Failed`() = runTest {
        status("missing")
        allowAnswers(ProcessResult(exitCode = null, timedOut = true))
        assertEquals(FirewallChange.Failed("Could not add the firewall rule: Windows took too long to change the firewall"), firewall.allow(rule))
    }

    @Test
    fun `added but still blocked (a policy) is Failed with what to check`() = runTest {
        status("blocked", "blocked")
        allowAnswers(ProcessResult.succeeded("added"))
        assertEquals(FirewallChange.Failed(WindowsFirewall.STILL_BLOCKED), firewall.allow(rule))
    }

    @Test
    fun `a Public network is explained instead of elevating (the rule covers private and domain)`() = runTest {
        status("public")
        val change = assertIs<FirewallChange.Failed>(firewall.allow(rule))
        assertEquals(WindowsFirewall.publicNetworkReason(rule), change.message)
        assertEquals(1, process.requests.size)
    }

    @Test
    fun `the packaged launcher gets a rule, a development run (java_exe) gets none`() {
        assertEquals(program, WindowsFirewall.packagedProgram(program, ReleaseChannel.Beta))
        assertEquals(
            """C:\Users\me\AppData\Local\MobiDeck\MobiDeck.exe""",
            WindowsFirewall.packagedProgram("""C:\Users\me\AppData\Local\MobiDeck\MobiDeck.exe""", ReleaseChannel.Stable),
        )
        assertNull(WindowsFirewall.packagedProgram("""C:\jdk\bin\java.exe""", ReleaseChannel.Beta))
        assertNull(WindowsFirewall.packagedProgram(program, ReleaseChannel.Stable)) // the other channel's launcher
        assertNull(WindowsFirewall.packagedProgram("MobiDeck Beta.exe", ReleaseChannel.Beta)) // not absolute
        assertNull(WindowsFirewall.packagedProgram(null, ReleaseChannel.Beta))
        assertEquals("""\\server\apps\MobiDeck Beta.exe""", WindowsFirewall.packagedProgram("""\\server\apps\MobiDeck Beta.exe""", ReleaseChannel.Beta))
    }

    @Test
    fun `firewallFor - Windows with a packaged launcher only`() {
        val windows = FakeFirewall()
        assertSame(windows, firewallFor(platformIsWindows = true, program = program) { windows })
        assertSame(NoFirewall, firewallFor(platformIsWindows = true, program = null) { windows })
        assertSame(NoFirewall, firewallFor(platformIsWindows = false, program = program) { windows })
    }

    @Test
    fun `the scripts - values from the environment only, validated before they reach netsh, one elevation`() {
        val allow = WindowsFirewall.ALLOW_SCRIPT.source
        val status = WindowsFirewall.STATUS_SCRIPT.source
        for (script in listOf(allow, status)) {
            assertTrue(script.length <= PowerShell.MAX_SCRIPT_CHARS)
            assertTrue("\$env:MOBIDECK_FIREWALL_RULE" in script && "\$env:MOBIDECK_FIREWALL_PROGRAM" in script)
            assertFalse("Invoke-Expression" in script || "iex " in script)
        }
        val remove = WindowsFirewall.REMOVE_SCRIPT.source
        for (script in listOf(allow, remove)) {
            // One elevation; UAC "No" is ERROR_CANCELLED from a Win32Exception, not English message text.
            assertEquals(1, Regex("Verb = 'runas'").findAll(script).count())
            assertTrue("[System.ComponentModel.Win32Exception]" in script && "NativeErrorCode -eq 1223" in script && "'declined'" in script)
            assertFalse("canceled by the user" in script || "Start-Process -FilePath" in script)
            assertTrue("^[A-Za-z0-9 ()._-]{1,80}\$" in script && "Contains('\"')" in script)
            assertTrue(script.length <= PowerShell.MAX_SCRIPT_CHARS)
        }
        for (script in listOf(allow, status, remove)) assertTrue("[Console]::OutputEncoding = [System.Text.Encoding]::UTF8" in script)
        assertTrue("'removed'" in remove && "'delete', 'rule', 'name=all', 'dir=in'" in remove)
        assertTrue("'added'" in allow && "'failed:" in allow)
        assertTrue("^[A-Za-z0-9 ()._-]{1,80}\$" in allow && "^[0-9]{1,5}\$" in allow && "Contains('\"')" in allow)
        assertTrue("profile=private,domain" in allow)
        // A Windows-prompt block rule is changed only into a private + domain allow rule: never opens Public.
        assertTrue("'new', 'action=allow', 'profile=private,domain'" in allow, "the blocked branch narrows to private,domain")
        assertTrue("'Any|Private|Domain'" in allow, "only blocks on private / domain networks count")
        assertFalse(Regex("new', 'action=allow'\\)").containsMatchIn(allow))
        // Status: a block rule counts only on a connected private / domain network; only-Public answers 'public'.
        assertTrue("\$privateProfiles" in status && "\$publicOnly" in status)
        assertTrue("'blocked'" in status && "'public'" in status && "'off'" in status && "'allowed'" in status && "'missing'" in status)
        // The rule names netsh gets are accepted by the script's own check.
        val nameRule = Regex("^[A-Za-z0-9 ()._-]{1,80}$")
        for (channel in ReleaseChannel.entries) assertTrue(nameRule.matches(FirewallRule.forChannel(channel, 65535).name))
    }

    @Test
    fun `remove runs the elevating remove script once, then checks`() = runTest {
        process.answer(WindowsFirewall.REMOVE_SCRIPT, ProcessResult.succeeded("removed\r\n"))
        status("missing")
        assertSame(FirewallRemoval.Removed, firewall.remove(rule))
        assertEquals(listOf(WindowsFirewall.REMOVE_SCRIPT.source, WindowsFirewall.STATUS_SCRIPT.source), process.scripts)
        assertEquals(WindowsFirewall.env(rule), process.requests[0].command.env)
        assertEquals(WindowsFirewall.ALLOW_TIMEOUT_MS, process.requests[0].timeoutMs)
    }

    @Test
    fun `remove - UAC No is Declined, nothing to remove is Removed, a rule left is Failed`() = runTest {
        process.answer(WindowsFirewall.REMOVE_SCRIPT, ProcessResult.succeeded("declined"))
        assertSame(FirewallRemoval.Declined, firewall.remove(rule))
        assertEquals(1, process.requests.size) // no check after a No

        val nothing = ScriptedWindowsProcess(fallback = ProcessResult.failed(1, "unexpected"))
            .answer(WindowsFirewall.REMOVE_SCRIPT, ProcessResult(exitCode = 1, stdout = "failed:netsh exited with 1"))
            .answer(WindowsFirewall.STATUS_SCRIPT, ProcessResult.succeeded("missing"))
        assertSame(FirewallRemoval.Removed, WindowsFirewall(PowerShellRunner(nothing)).remove(rule))

        val left = ScriptedWindowsProcess(fallback = ProcessResult.failed(1, "unexpected"))
            .answer(WindowsFirewall.REMOVE_SCRIPT, ProcessResult.succeeded("removed"))
            .answer(WindowsFirewall.STATUS_SCRIPT, ProcessResult.succeeded("allowed"))
        assertEquals(
            FirewallRemoval.Failed("Could not remove the firewall rule: ${WindowsFirewall.STILL_ALLOWED}"),
            WindowsFirewall(PowerShellRunner(left)).remove(rule),
        )

        val refused = ScriptedWindowsProcess(fallback = ProcessResult.failed(1, "unexpected"))
            .answer(WindowsFirewall.REMOVE_SCRIPT, ProcessResult(exitCode = 1, stdout = "failed:Access is denied"))
            .answer(WindowsFirewall.STATUS_SCRIPT, ProcessResult.succeeded("allowed"))
        assertEquals(
            FirewallRemoval.Failed("Could not remove the firewall rule: Access is denied"),
            WindowsFirewall(PowerShellRunner(refused)).remove(rule),
        )
    }

    @Test
    fun `NoFirewall has nothing to remove`() = runTest {
        assertSame(FirewallRemoval.Removed, NoFirewall.remove(rule))
    }
}
