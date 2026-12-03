package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.HelperScripts
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.systemEdges
import dev.youdroid.mobideck.desktop.server.companion.windowsEdges
import dev.youdroid.mobideck.desktop.server.fakes.FakeFirewall
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedWindowsProcess
import dev.youdroid.mobideck.desktop.server.firewall.FirewallChange
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRule
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus
import dev.youdroid.mobideck.desktop.server.firewall.NoFirewall
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.settings.FileInstanceLock
import java.nio.file.Files
import org.junit.Assume
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest

/** Phase 7 FOUNDATION seams: PowerShell argv, the process edge, the firewall port, the Windows lock path, the Windows edge factory. */
class Phase7SeamsTest {
    private val quoted = PowerShellScript.constant("quoted", "\$x = \"a b\"; Write-Output \"\$x\" 'ü' `\"")

    @Test
    fun `scripts run as -EncodedCommand of the UTF-16LE text, argv only, with the fixed flags`() {
        val command = PowerShell.command(quoted, env = mapOf("MD_APP" to "Outlook"))
        assertEquals("powershell.exe", command.file)
        assertEquals(listOf("-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand"), command.args.dropLast(1))
        val encoded = command.args.last()
        assertEquals(quoted.source, Base64.getDecoder().decode(encoded).toString(Charsets.UTF_16LE))
        assertTrue(encoded.none { it == '"' || it == ' ' || it == '\'' }, "nothing for a Windows command line to re-quote")
        assertEquals(mapOf("MD_APP" to "Outlook"), command.env)
        assertEquals(quoted.source, PowerShell.scriptOf(command))
        assertFalse(PowerShell.isSta(command))
    }

    @Test
    fun `-STA goes before the script and scriptOf ignores other commands`() {
        val command = PowerShell.command(quoted, sta = true, delayBeforeMs = 40)
        assertEquals(listOf("-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-STA", "-EncodedCommand"), command.args.dropLast(1))
        assertTrue(PowerShell.isSta(command))
        assertEquals(40, command.delayBeforeMs)
        assertNull(PowerShell.scriptOf(Command("netsh.exe", listOf("advfirewall"))))
        assertNull(PowerShell.scriptOf(Command("powershell.exe", listOf("-NoProfile", "-Command", "Get-Date"))))
    }

    @Test
    fun `a script too long for a Windows command line is refused, the reference's largest fits`() {
        val input = PowerShellScript.resource("windows-input-helper.ps1")
        assertEquals(HelperScripts.WINDOWS_INPUT_HELPER_PS, input.source, "the resource is the reference constant")
        val line = PowerShell.command(input).args.sumOf { it.length + 3 }
        assertTrue(line < 32_767, "$line chars")
        assertFailsWith<IllegalArgumentException> { PowerShell.command(PowerShellScript.constant("big", "x".repeat(PowerShell.MAX_SCRIPT_CHARS + 1))) }
        assertFailsWith<IllegalArgumentException> { PowerShellScript.resource("../secrets.ps1") }
        assertFailsWith<IllegalArgumentException> { PowerShellScript.resource("missing.ps1") }
    }

    @Test
    fun `the scripted process answers by script, then by executable, and records requests`() = runTest {
        val other = PowerShellScript.constant("other", "Get-Date")
        val process = ScriptedWindowsProcess()
            .answer(quoted, ProcessResult.succeeded("one"), ProcessResult.succeeded("two"))
            .answer("netsh.exe", ProcessResult.failed(1, "denied"))
        val runner = PowerShellRunner(process)
        assertEquals("one", runner.run(quoted).stdout)
        assertEquals("two", runner.run(quoted, stdin = "line\n").stdout)
        assertEquals("two", runner.run(quoted).stdout, "the last answer repeats")
        assertTrue(runner.run(other).ok, "fallback")
        assertEquals("denied", process.run(ProcessRequest(Command("netsh.exe", emptyList()))).stderr)
        assertEquals(listOf(quoted.source, quoted.source, quoted.source, other.source), process.scripts)
        assertEquals("line\n", process.requests[1].stdin)
    }

    @Test
    fun `the system process runs argv with env and stdin, reports exit codes, timeouts and missing executables`() = runBlocking {
        Assume.assumeTrue("uses /bin/sh", Platform.current() != Platform.Windows)
        val echo = SystemWindowsProcess.run(ProcessRequest(Command("/bin/sh", listOf("-c", "printf %s \"\$MD_V\"; cat; echo err >&2; exit 3"), mapOf("MD_V" to "v ")), stdin = "in"))
        assertEquals(3, echo.exitCode)
        assertEquals("v in", echo.stdout)
        assertEquals("err\n", echo.stderr)
        assertFalse(echo.ok)

        val slow = SystemWindowsProcess.run(ProcessRequest(Command("/bin/sleep", listOf("5")), timeoutMs = 200))
        assertTrue(slow.timedOut)
        assertNull(slow.exitCode)

        assertEquals(ProcessResult.NOT_STARTED, SystemWindowsProcess.run(ProcessRequest(Command("/no/such/tool", emptyList()))))
    }

    @Test
    fun `firewall rules are per channel and port, the fakes and the macOS stand-in answer as documented`() = runTest {
        val rule = FirewallRule.forChannel(ReleaseChannel.Beta, 7711)
        assertEquals("MobiDeck Beta (TCP 7711)", rule.name)
        assertEquals(listOf(5353), rule.udpPorts)
        assertEquals("MobiDeck (TCP 7710)", FirewallRule.forChannel(ReleaseChannel.Stable, 7710).name)

        assertIs<FirewallStatus.NotNeeded>(NoFirewall.status(rule))
        assertIs<FirewallChange.Failed>(NoFirewall.allow(rule))

        val firewall = FakeFirewall()
        assertEquals(FirewallStatus.Missing, firewall.status(rule))
        assertEquals(FirewallChange.Added, firewall.allow(rule))
        assertEquals(FirewallStatus.Allowed, firewall.status(rule))
        val declined = FakeFirewall(onAllow = FirewallChange.Declined)
        declined.allow(rule)
        assertEquals(FirewallStatus.Missing, declined.status(rule))
        assertEquals(listOf(rule), declined.allowed)
    }

    @Test
    fun `the Windows instance lock lives in LOCALAPPDATA, created on first use, one per channel`() {
        val local = Files.createTempDirectory("md-localappdata")
        val env = mapOf("LOCALAPPDATA" to local.toString())
        val beta = FileInstanceLock.forPlatform(ReleaseChannel.Beta.bundleId, Platform.Windows, env::get)
        assertEquals(local.resolve("dev.youdroid.mobideck").resolve("${ReleaseChannel.Beta.bundleId}.lock"), beta.path)
        // Never a per-user MSI's install folder (%LOCALAPPDATA%\<appName>): an uninstall must remove that whole.
        for (channel in ReleaseChannel.entries) assertNotEquals(channel.appName, FileInstanceLock.WINDOWS_FOLDER)
        assertFalse(Files.exists(beta.path.parent), "nothing created before tryAcquire")
        try {
            assertTrue(beta.tryAcquire())
            assertTrue(Files.isRegularFile(beta.path))
            val stable = FileInstanceLock.forPlatform(ReleaseChannel.Stable.bundleId, Platform.Windows, env::get)
            assertTrue(stable.tryAcquire(), "beta and stable never block each other")
            stable.release()
        } finally {
            beta.release()
        }
        val temp = local.toString()
        assertEquals(FileInstanceLock.forApp("x", temp).path, FileInstanceLock.forPlatform("x", Platform.Mac, env::get, temp).path)
        assertEquals(FileInstanceLock.forApp("x", temp).path, FileInstanceLock.forPlatform("x", Platform.Windows, { null }, temp).path, "no LOCALAPPDATA → temp")
    }

    @Test
    fun `systemEdges hands Windows to its own factory, which starts nothing on construction`() {
        val scope = CoroutineScope(Job())
        val edges = systemEdges(dryRun = true, logger = ServerLogger.SILENT, platform = Platform.Windows, scope = scope)
        assertEquals(Platform.Windows, edges.platform)
        assertNotNull(edges.inputInjector, "the SendInput helper slot")
        assertNull(edges.camera, "no camera on Windows")
        assertNull(edges.responsibleApp(), "no Accessibility on Windows")
        assertNull(edges.downloads, "a dry run keeps received files in the data folder")
        edges.inputInjector?.close()

        val process = ScriptedWindowsProcess()
        val direct = windowsEdges(dryRun = true, logger = ServerLogger.SILENT, scope = scope, process = process)
        assertEquals(Platform.Windows, direct.platform)
        direct.inputInjector?.close()
        assertTrue(process.requests.isEmpty())
        scope.cancel()
    }
}
