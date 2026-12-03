package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.actions.HelperScripts
import dev.youdroid.mobideck.desktop.server.actions.HotkeyKeys
import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Port of desktop-companion/src/remote-input/commands.test.ts.
class InputCommandsTest {
    private fun line(command: InputCommand, platform: Platform = Platform.Mac): String =
        assertIs<EncodedCommand.Line>(InputCommands.encode(command, platform)).line

    @Test
    fun `encodes moves and scrolls as rounded integers`() {
        assertEquals("m 3 -8", line(InputCommand.Move(3.4, -7.6)))
        assertEquals("s 0 40", line(InputCommand.Scroll(0.0, 40.0), Platform.Windows))
        assertEquals("m 0 0", line(InputCommand.Move(-0.2, Double.NaN)))
        assertEquals("m -7 3", line(InputCommand.Move(-7.5, 2.5)), "halves round towards +infinity, as Math.round")
    }

    @Test
    fun `encodes buttons with whitelisted letters`() {
        assertEquals("b l d", line(InputCommand.Button(PointerButton.Left, down = true)))
        assertEquals("b r u", line(InputCommand.Button(PointerButton.Right, down = false)))
        assertEquals("b m d", line(InputCommand.Button(PointerButton.Middle, down = true), Platform.Windows))
    }

    @Test
    fun `sends text only as base64, so nothing from the phone reaches script syntax`() {
        val text = "héllo \"world\"\n\t\$(rm -rf) 👍🏽"
        val encoded = line(InputCommand.Text(text))
        assertTrue(Regex("^t [A-Za-z0-9+/=]+$").matches(encoded))
        assertEquals(text, Base64.getDecoder().decode(encoded.drop(2)).toString(Charsets.UTF_8))
    }

    @Test
    fun `encodes mac keys as virtual key codes plus CGEvent flags`() {
        assertEquals("k 8 1048576", line(InputCommand.Key("c", listOf(Modifier.Cmd))))
        assertEquals("k 36 0", line(InputCommand.Key("enter", emptyList())))
        assertEquals("k 123 ${0x20000 or 0x80000}", line(InputCommand.Key("left", listOf(Modifier.Shift, Modifier.Alt))))
    }

    @Test
    fun `encodes windows keys as VK codes with modifier VKs`() {
        assertEquals("k 67 17", line(InputCommand.Key("c", listOf(Modifier.Ctrl)), Platform.Windows))
        assertEquals("k 135 -", line(InputCommand.Key("f24", emptyList()), Platform.Windows))
        assertEquals("k 9 18,16", line(InputCommand.Key("tab", listOf(Modifier.Alt, Modifier.Shift)), Platform.Windows))
    }

    @Test
    fun `refuses keys that do not exist on the platform`() {
        val refused = assertIs<EncodedCommand.Refused>(InputCommands.encode(InputCommand.Key("f21", emptyList()), Platform.Mac))
        assertTrue("does not exist on macOS" in refused.message)
    }

    @Test
    fun `maps every hotkey key name on both platforms except F21 to F24 on macOS`() {
        for (name in HotkeyKeys.KEY_NAMES) {
            assertNotNull(InputCommands.windowsVirtualKey(name), "windows $name")
            if (Regex("^f2[1-4]$").matches(name)) assertNull(InputCommands.macKeyCode(name)) else assertNotNull(InputCommands.macKeyCode(name), "mac $name")
        }
    }

    @Test
    fun `maps cmd and win to the same modifier`() {
        assertEquals(0x100000, InputCommands.macModifierFlags(listOf(Modifier.Cmd, Modifier.Win)))
        assertEquals(listOf(0x5b, 0x11), InputCommands.windowsModifierKeys(listOf(Modifier.Cmd, Modifier.Win, Modifier.Ctrl)))
    }

    @Test
    fun `parses ok, ax and err replies`() {
        assertEquals(HelperReply.Ok(""), InputCommands.parseReply("ok"))
        assertEquals(HelperReply.Ok("dry move"), InputCommands.parseReply("ok dry move"))
        assertEquals(HelperReply.AccessibilityBlocked, InputCommands.parseReply("ax"))
        assertEquals(HelperReply.Error("bad button"), InputCommands.parseReply("err bad button"))
        assertIs<HelperReply.Error>(InputCommands.parseReply("garbage"))
    }

    @Test
    fun `mac helper is the constant JXA script with a dry-run switch that skips CGEventPost`() {
        val spec = helperSpawnSpec(Platform.Mac, dryRun = false)
        assertEquals("/usr/bin/osascript", spec.file)
        assertEquals(listOf("-l", "JavaScript", "-e", HelperScripts.MAC_INPUT_HELPER_JXA), spec.args)
        assertEquals(emptyMap(), spec.env)
        assertEquals(mapOf("MD_INPUT_DRY_RUN" to "1"), helperSpawnSpec(Platform.Mac, dryRun = true).env)
        // The single place events are posted is guarded by DRY.
        assertEquals(1, Regex("CGEventPost\\(").findAll(HelperScripts.MAC_INPUT_HELPER_JXA).count())
        assertTrue("if (DRY) { posted.push(what); return; }\n  \$.CGEventPost" in HelperScripts.MAC_INPUT_HELPER_JXA)
        assertTrue("AXIsProcessTrusted" in HelperScripts.MAC_INPUT_HELPER_JXA)
    }

    @Test
    fun `windows helper is the constant PowerShell script whose SendInput is skipped in dry run`() {
        val spec = helperSpawnSpec(Platform.Windows, dryRun = true)
        assertEquals("powershell.exe", spec.file)
        assertEquals(HelperScripts.WINDOWS_INPUT_HELPER_PS, PowerShell.scriptOf(dev.youdroid.mobideck.desktop.server.actions.Command(spec.file, spec.args)))
        assertEquals(mapOf("MD_INPUT_DRY_RUN" to "1"), spec.env)
        assertTrue(Regex("if \\(Dry\\) return true;\\s*return SendInput").containsMatchIn(HelperScripts.WINDOWS_INPUT_HELPER_PS))
        assertEquals(1, Regex("SendInput\\(1").findAll(HelperScripts.WINDOWS_INPUT_HELPER_PS).count())
    }
}
