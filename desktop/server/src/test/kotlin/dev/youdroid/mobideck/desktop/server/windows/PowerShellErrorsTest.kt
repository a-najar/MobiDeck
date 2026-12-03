package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.actions.ActionFailures
import dev.youdroid.mobideck.desktop.server.actions.ProcessOutcome
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedWindowsProcess
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRule
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus
import dev.youdroid.mobideck.desktop.server.firewall.WindowsFirewall
import dev.youdroid.mobideck.desktop.server.images.describeImageFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/**
 * Phase 7 review: Windows PowerShell 5.1 started with -EncodedCommand and a redirected stderr writes
 * its errors as CLIXML. The phone and Settings must show the error, never "#< CLIXML".
 */
class PowerShellErrorsTest {
    /** What powershell.exe 5.1 writes for `Get-Item C:\nope` in minishell mode (one line, as on Windows). */
    private val clixml = "#< CLIXML\r\n" +
        "<Objs Version=\"1.1.0.1\" xmlns=\"http://schemas.microsoft.com/powershell/2004/04\">" +
        "<Obj S=\"progress\" RefId=\"0\"><TN RefId=\"0\"><T>System.Management.Automation.PSCustomObject</T></TN><MS><I64 N=\"SourceId\">1</I64></MS></Obj>" +
        "<S S=\"Error\">Get-Item : Cannot find path 'C:\\nope' because it does not exist._x000D__x000A_</S>" +
        "<S S=\"Error\">At line:1 char:1_x000D__x000A_</S>" +
        "<S S=\"Error\">+ Get-Item C:\\nope &amp; &lt;x&gt; _x005F_x000D_ &#233;_x000D__x000A_</S>" +
        "</Objs>"

    @Test
    fun `CLIXML error records become the text PowerShell would have printed`() {
        assertEquals(
            "Get-Item : Cannot find path 'C:\\nope' because it does not exist.\r\nAt line:1 char:1\r\n+ Get-Item C:\\nope & <x> _x000D_ \u00e9\r\n",
            PowerShellErrors.readable(clixml),
        )
    }

    @Test
    fun `plain stderr is unchanged, text before the header is kept`() {
        assertEquals("osascript: execution error (-1719)\n", PowerShellErrors.readable("osascript: execution error (-1719)\n"))
        assertEquals("", PowerShellErrors.readable(""))
        assertEquals("warning\r\n", PowerShellErrors.readable("warning\r\n#< CLIXML\r\n<Objs Version=\"1.1.0.1\"></Objs>"))
    }

    @Test
    fun `a failed Windows action tells the phone the real error`() {
        assertEquals(
            "Action failed: Get-Item : Cannot find path 'C:\\nope' because it does not exist.",
            ActionFailures.describe(ProcessOutcome.Failed(clixml)),
        )
        assertEquals(
            "Get-Item : Cannot find path 'C:\\nope' because it does not exist.",
            describeImageFailure(ProcessOutcome.Failed(clixml)),
        )
    }

    @Test
    fun `a failed firewall check shows the real error in Settings`() = runTest {
        val process = ScriptedWindowsProcess(fallback = ProcessResult.failed(1, clixml))
        val rule = FirewallRule.forChannel(ReleaseChannel.Beta, 7711, """C:\Users\me\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe""")
        assertEquals(
            FirewallStatus.Unknown("Get-Item : Cannot find path 'C:\\nope' because it does not exist."),
            WindowsFirewall(PowerShellRunner(process)).status(rule),
        )
    }
}
