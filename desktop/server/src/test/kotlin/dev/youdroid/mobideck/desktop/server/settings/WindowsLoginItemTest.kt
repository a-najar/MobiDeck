package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.fakes.FakeRegistry
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedWindowsProcess
import dev.youdroid.mobideck.desktop.server.fakes.WindowsCommandLine
import dev.youdroid.mobideck.desktop.server.windows.ProcessResult
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 7 WIN-PACKAGING: start at login through `HKCU\…\Run`, against an in-memory reg.exe. Nothing touches a registry. */
class WindowsLoginItemTest {
    private val launcher = """C:\Users\me\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe"""
    private val registry = FakeRegistry()
    private val beta = WindowsLoginItem(launcher, ReleaseChannel.Beta, registry)
    private val run = WindowsLoginItem.RUN_KEY
    private val approved = WindowsLoginItem.STARTUP_APPROVED_KEY

    @Test
    fun `off until enabled, then a Run value named after the channel that starts the launcher tray only`() {
        assertFalse(beta.isEnabled())
        assertEquals(LoginItemStatus.Disabled, beta.status())

        beta.setEnabled(true)

        assertEquals(FakeRegistry.Value("REG_SZ", "\"$launcher\" --at-login"), registry.get(run, "MobiDeck Beta"))
        assertTrue(beta.isEnabled())
        assertEquals(LoginItemStatus.Enabled, beta.status())
    }

    @Test
    fun `turning it off deletes the value, and is a no-op when there is none`() {
        beta.setEnabled(true)
        beta.setEnabled(false)
        assertNull(registry.get(run, "MobiDeck Beta"))
        beta.setEnabled(false) // no reg delete of a missing value (it would fail)
        assertFalse(beta.isEnabled())
    }

    @Test
    fun `reg_exe argv - HKCU only, REG_SZ, forced, no shell`() {
        beta.setEnabled(true)
        val add = registry.requests.map { it.command }.first { it.args.first() == "add" }
        assertEquals("reg.exe", add.file)
        assertEquals(listOf("add", run, "/v", "MobiDeck Beta", "/t", "REG_SZ", "/d"), add.args.take(7))
        assertEquals("/f", add.args.last())
        assertTrue(registry.requests.all { it.command.file == "reg.exe" && it.command.args[1].startsWith("HKCU\\") })
    }

    @Test
    fun `the quoted data survives Java's Windows quoting byte for byte`() {
        val data = WindowsLoginItem.runValueData(launcher)
        assertEquals(data, WindowsCommandLine.roundTrip(windowsArgument(data)))
        // Without the escaping the quotes inside would be lost.
        assertFalse(WindowsCommandLine.roundTrip(data) == data)
    }

    @Test
    fun `windowsArgument round-trips quotes and backslashes (the MSVC rules)`() {
        for (value in listOf(
            "plain",
            "with space",
            "\"quoted\"",
            """a\"b""",
            """C:\dir\""",
            """say "hi" \\server\share\""",
            """\\"""",
            "\"C:\\Program Files\\App\\app.exe\" --flag",
        )) {
            assertEquals(value, WindowsCommandLine.roundTrip(windowsArgument(value)), value)
        }
        assertEquals("unchanged \\ text", windowsArgument("unchanged \\ text"))
    }

    @Test
    fun `switched off in Task Manager counts as off, and turning it on here clears that`() {
        beta.setEnabled(true)
        registry.put(approved, "MobiDeck Beta", "030000000000000000000000", type = "REG_BINARY")
        assertEquals(LoginItemStatus.Disabled, beta.status())

        beta.setEnabled(true)

        assertNull(registry.get(approved, "MobiDeck Beta"))
        assertEquals(LoginItemStatus.Enabled, beta.status())
    }

    @Test
    fun `Task Manager's enabled marker keeps it on`() {
        beta.setEnabled(true)
        registry.put(approved, "MobiDeck Beta", "020000000000000000000000", type = "REG_BINARY")
        assertTrue(beta.isEnabled())
    }

    @Test
    fun `the StartupApproved byte - odd is disabled`() {
        assertTrue(WindowsLoginItem.disabledInTaskManager("MobiDeck Beta    REG_BINARY    030000000000000000000000"))
        assertTrue(WindowsLoginItem.disabledInTaskManager("MobiDeck Beta    REG_BINARY    07000000"))
        assertFalse(WindowsLoginItem.disabledInTaskManager("MobiDeck Beta    REG_BINARY    020000000000000000000000"))
        assertFalse(WindowsLoginItem.disabledInTaskManager("MobiDeck Beta    REG_BINARY    06000000"))
        assertFalse(WindowsLoginItem.disabledInTaskManager(""))
    }

    @Test
    fun `a failed change throws IOException with reg's message (the Settings row shows it)`() {
        registry.failNext = "ERROR: Access is denied."
        val error = assertFailsWith<IOException> { beta.setEnabled(true) }
        assertEquals("ERROR: Access is denied.", error.message)
    }

    @Test
    fun `reg_exe missing - off, and a change says so`() {
        val missing = WindowsLoginItem(launcher, ReleaseChannel.Beta, ScriptedWindowsProcess(ProcessResult.NOT_STARTED))
        assertFalse(missing.isEnabled())
        assertEquals("reg.exe could not be started", assertFailsWith<IOException> { missing.setEnabled(true) }.message)
    }

    @Test
    fun `beta and stable use their own value, side by side`() {
        val stable = WindowsLoginItem("""C:\Users\me\AppData\Local\MobiDeck\MobiDeck.exe""", ReleaseChannel.Stable, registry)
        beta.setEnabled(true)
        assertFalse(stable.isEnabled())
        stable.setEnabled(true)
        beta.setEnabled(false)
        assertTrue(stable.isEnabled())
        assertEquals(setOf("MobiDeck"), registry.values[run.lowercase()]!!.keys)
    }

    @Test
    fun `stable adopts the Electron app's Run value - ours on, theirs gone`() {
        val stableLauncher = """C:\Users\me\AppData\Local\MobiDeck\MobiDeck.exe"""
        registry.put(run, "electron.app.MobiDeck", "C:\\Users\\me\\AppData\\Local\\Programs\\MobiDeck\\MobiDeck.exe")
        val stable = WindowsLoginItem(stableLauncher, ReleaseChannel.Stable, registry)

        stable.adoptLegacy()

        assertNull(registry.get(run, "electron.app.MobiDeck"))
        assertEquals("\"$stableLauncher\" --at-login", registry.get(run, "MobiDeck")?.data)
        assertTrue(stable.isEnabled())
        stable.adoptLegacy() // idempotent
        assertEquals(setOf("MobiDeck"), registry.values[run.lowercase()]!!.keys)
    }

    @Test
    fun `the beta never touches the Electron app's value, and stable without one changes nothing`() {
        registry.put(run, "electron.app.MobiDeck", "x")
        beta.adoptLegacy()
        assertEquals("x", registry.get(run, "electron.app.MobiDeck")?.data)
        assertFalse(beta.isEnabled())

        val clean = FakeRegistry()
        WindowsLoginItem("""C:\x\MobiDeck.exe""", ReleaseChannel.Stable, clean).adoptLegacy()
        assertTrue(clean.values.isEmpty())
        assertTrue(clean.requests.none { it.command.args.first() != "query" })
    }

    @Test
    fun `forThisProcess - the packaged launcher only`() {
        assertIs<WindowsLoginItem>(WindowsLoginItem.forThisProcess(ReleaseChannel.Beta, launcher, registry))
        val dev = WindowsLoginItem.forThisProcess(ReleaseChannel.Beta, """C:\jdk\bin\java.exe""", registry)
        assertEquals(LoginItemStatus.Unavailable(LaunchAgentLoginItem.DEV_RUN_MESSAGE), dev.status())
        assertIs<UnavailableLoginItem>(WindowsLoginItem.forThisProcess(ReleaseChannel.Beta, null, registry))
        assertTrue(registry.requests.isEmpty()) // choosing starts nothing
    }
}
