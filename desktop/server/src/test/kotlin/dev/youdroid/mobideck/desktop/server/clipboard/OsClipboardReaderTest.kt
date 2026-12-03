package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.OsClipboardScripts.MAC_CLIPBOARD_JXA
import dev.youdroid.mobideck.desktop.server.clipboard.OsClipboardScripts.MAC_CONCEALED_TYPES
import dev.youdroid.mobideck.desktop.server.clipboard.OsClipboardScripts.WINDOWS_CLIPBOARD_SCRIPT
import dev.youdroid.mobideck.desktop.server.clipboard.OsClipboardScripts.WINDOWS_CONCEALED_FORMATS
import dev.youdroid.mobideck.desktop.server.clipboard.OsClipboardScripts.clipboardCommand
import dev.youdroid.mobideck.desktop.server.clipboard.OsClipboardScripts.parseClipboardOutput
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest

/**
 * Port of desktop-companion/src/clipboard/os-reader.test.ts: the real reader's commands are only
 * BUILT and checked here (dry run) and fed canned output through a fake runner. Nothing reads this
 * computer's clipboard.
 */
class OsClipboardReaderTest {
    @Test
    fun `macOS - a constant JXA script and the change count travels in the environment`() {
        val command = assertNotNull(clipboardCommand(Platform.Mac, 41))
        assertEquals("/usr/bin/osascript", command.file)
        assertEquals(listOf("-l", "JavaScript", "-e", MAC_CLIPBOARD_JXA), command.args)
        assertEquals(mapOf("MD_MAX" to "2000", "MD_SINCE" to "41"), command.env)
        assertEquals("", clipboardCommand(Platform.Mac, null)?.env?.get("MD_SINCE"))
        for (type in MAC_CONCEALED_TYPES) assertTrue(MAC_CLIPBOARD_JXA.contains("\"$type\""), type)
        assertTrue(MAC_CLIPBOARD_JXA.contains("org.nspasteboard.ConcealedType"))
        assertTrue(MAC_CLIPBOARD_JXA.contains("changeCount"))
        // Read-only: never writes the pasteboard or posts events.
        assertFalse(Regex("setString|clearContents|CGEventPost|writeObjects").containsMatchIn(MAC_CLIPBOARD_JXA))
    }

    @Test
    fun `the JXA script is the reference's - the concealed list is a JSON array constant`() {
        assertTrue(MAC_CLIPBOARD_JXA.startsWith("ObjC.import('AppKit');\nvar HIDDEN = [\"org.nspasteboard.ConcealedType\","))
        assertTrue(MAC_CLIPBOARD_JXA.contains("var pb = \$.NSPasteboard.generalPasteboard;"))
        assertTrue(MAC_CLIPBOARD_JXA.endsWith("return JSON.stringify({ changeCount: count, text: text });\n}"))
    }

    @Test
    fun `Windows - a constant PowerShell script that skips excluded-from-history formats`() {
        val command = assertNotNull(clipboardCommand(Platform.Windows, 5))
        assertEquals("powershell.exe", command.file)
        // Phase 7: `-STA` as in the reference; the script as -EncodedCommand instead of -Command.
        assertEquals(PowerShell.FLAGS + listOf("-STA", "-EncodedCommand"), command.args.dropLast(1))
        assertEquals(WINDOWS_CLIPBOARD_SCRIPT, PowerShell.scriptOf(command))
        assertEquals(mapOf("MD_MAX" to "2000"), command.env)
        for (format in WINDOWS_CONCEALED_FORMATS) assertTrue(WINDOWS_CLIPBOARD_SCRIPT.contains("'$format'"), format)
        assertFalse(Regex("SetText|SetDataObject|Clear\\(\\)|SendKeys").containsMatchIn(WINDOWS_CLIPBOARD_SCRIPT))
    }

    @Test
    fun `parses the helper output strictly`() {
        assertEquals(ClipboardSnapshot(changeCount = 3, text = "hi"), parseClipboardOutput("{\"changeCount\":3,\"text\":\"hi\"}\n"))
        assertEquals(ClipboardSnapshot(changeCount = 3), parseClipboardOutput("{\"changeCount\":3}"))
        assertEquals(ClipboardSnapshot(changeCount = 3, concealed = true), parseClipboardOutput("{\"changeCount\":3,\"concealed\":true,\"text\":\"leak\"}"))
        assertEquals(ClipboardSnapshot(tooLong = true), parseClipboardOutput("{\"tooLong\":true}"))
        assertEquals(ClipboardSnapshot(tooLong = true), parseClipboardOutput("{\"text\":\"${"x".repeat(2001)}\"}"))
        assertEquals(ClipboardSnapshot(text = "hé 👍"), parseClipboardOutput("{\"text\":\"hé 👍\"}"))
        assertEquals(ClipboardSnapshot(), parseClipboardOutput("{}"))
        for (bad in listOf("", "not json", "[]", "null", "{\"changeCount\":\"3\"}", "{\"changeCount\":1.5}")) {
            assertNull(parseClipboardOutput(bad), bad)
        }
    }

    @Test
    fun `the reader runs the command through the injected runner only`() = runTest {
        val seen = mutableListOf<Command>()
        val reader = assertNotNull(
            OsClipboardReader.forPlatform(Platform.Mac) { command ->
                seen += command
                "{\"changeCount\":7,\"text\":\"copied\"}"
            },
        )
        assertEquals(1_000L, reader.pollIntervalMs)
        assertEquals(ClipboardSnapshot(changeCount = 7, text = "copied"), reader.poll(6))
        assertEquals("copied", reader.readText())
        assertEquals(2, seen.size)
        assertEquals("6", seen[0].env["MD_SINCE"])
        assertEquals("", seen[1].env["MD_SINCE"])
    }

    @Test
    fun `readText never returns concealed text and bad output is an error`() = runTest {
        val reader = OsClipboardReader(Platform.Windows, { "{\"concealed\":true}" }, Dispatchers.Unconfined)
        assertEquals(2_000L, reader.pollIntervalMs)
        assertNull(reader.readText())
        val broken = OsClipboardReader(Platform.Mac, { "garbage" }, Dispatchers.Unconfined)
        assertFailsWith<IOException> { broken.poll(null) }
    }

    @Test
    fun `has no reader on unsupported platforms`() {
        assertNull(OsClipboardReader.forPlatform(Platform.Unsupported) { "{}" })
        assertNull(clipboardCommand(Platform.Unsupported, null))
    }
}
