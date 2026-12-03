package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.HelperScripts
import dev.youdroid.mobideck.desktop.server.actions.MediaCommand
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Windows scripts: resources byte-identical to the reference (checked from the TypeScript side by
 * desktop-companion/src/helper-scripts-sync.test.ts), all short enough for `-EncodedCommand`, and no
 * Windows edge left on `-Command`.
 */
class WindowsScriptsTest {
    private val all = mapOf(
        "windows-sendkeys.ps1" to WindowsScripts.SEND_KEYS,
        "windows-start-app.ps1" to WindowsScripts.START_APP,
        "windows-input-helper.ps1" to WindowsScripts.INPUT_HELPER,
        "windows-meeting.ps1" to WindowsScripts.MEETING,
        "windows-levels.ps1" to WindowsScripts.LEVELS,
        "windows-set-volume.ps1" to WindowsScripts.SET_VOLUME,
        "windows-set-brightness.ps1" to WindowsScripts.SET_BRIGHTNESS,
        "windows-frontmost.ps1" to WindowsScripts.FRONTMOST,
        "windows-clipboard.ps1" to WindowsScripts.CLIPBOARD,
        "windows-app-icon.ps1" to WindowsScripts.APP_ICON,
        "windows-image-file.ps1" to WindowsScripts.IMAGE_FILE,
        "windows-outlook-unread.ps1" to WindowsScripts.OUTLOOK_UNREAD,
    )

    @Test
    fun `every script is its resource, fits a command line and round-trips through -EncodedCommand`() {
        for ((name, script) in all) {
            assertEquals(name, script.name)
            assertTrue(script.source.isNotBlank(), name)
            assertTrue(script.source.length <= PowerShell.MAX_SCRIPT_CHARS, name)
            assertEquals(script.source, PowerShell.scriptOf(PowerShell.command(script)), name)
            assertFalse(script.source.contains("\r"), "$name: LF line ends, as the TypeScript template literal")
        }
        assertEquals(HelperScripts.WINDOWS_INPUT_HELPER_PS, WindowsScripts.INPUT_HELPER.source)
        assertEquals(HelperScripts.WINDOWS_MEETING_PS, WindowsScripts.MEETING.source)
    }

    @Test
    fun `scripts read their values from the environment, never from template holes`() {
        assertEquals("Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait(\$env:MD_KEYS)", WindowsScripts.SEND_KEYS.source)
        assertEquals("Start-Process -FilePath \$env:MD_APP", WindowsScripts.START_APP.source)
        assertTrue("\$env:MD_VALUE" in WindowsScripts.SET_VOLUME.source && "InvariantCulture" in WindowsScripts.SET_VOLUME.source)
        assertTrue("\$env:MD_VALUE" in WindowsScripts.SET_BRIGHTNESS.source)
        assertTrue("\$env:MD_PARENT_PID" in WindowsScripts.LEVELS.source && "\$env:MD_PARENT_PID" in WindowsScripts.FRONTMOST.source)
        assertTrue("\$env:MD_MAX" in WindowsScripts.CLIPBOARD.source)
        assertTrue("\$env:MD_OUT" in WindowsScripts.APP_ICON.source && "\$env:MD_IN" in WindowsScripts.IMAGE_FILE.source)
        assertTrue("GetActiveObject('Outlook.Application')" in WindowsScripts.OUTLOOK_UNREAD.source, "only a running Outlook")
        // The levels / frontmost loops were Kotlin templates before phase 7: nothing left unexpanded.
        for ((name, script) in all) assertFalse(Regex("""\$\{[A-Za-z_.]+}""").containsMatchIn(script.source), name)
    }

    @Test
    fun `media keys are six constant scripts, nothing else is accepted`() {
        for ((command, vk) in WindowsCommands.MEDIA_VIRTUAL_KEYS) {
            assertEquals("(New-Object -ComObject WScript.Shell).SendKeys([char]$vk)", WindowsScripts.mediaKey(vk).source, command.name)
        }
        assertEquals(MediaCommand.entries.toSet(), WindowsCommands.MEDIA_VIRTUAL_KEYS.keys)
        assertFailsWith<IllegalArgumentException> { WindowsScripts.mediaKey(172) }
        assertFailsWith<IllegalArgumentException> { WindowsScripts.mediaKey(180) }
    }

    @Test
    fun `no Windows edge starts PowerShell with -Command any more`() {
        val sources = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(sources.size > 50, "run from the :desktop:server project dir")
        val offenders = sources.filter { file ->
            file.readLines().any { line -> "\"-Command\"" in line && !line.trimStart().startsWith("//") && !line.trimStart().startsWith("*") }
        }
        assertEquals(emptyList(), offenders.map { it.name })
    }
}
