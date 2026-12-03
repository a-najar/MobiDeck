package dev.youdroid.mobideck.desktop.server.actions

import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

// Port of the command-building cases of desktop-companion/src/live/meeting.test.ts.
class MeetingCommandsTest {
    private val builder = ReferenceCommandBuilder()

    private fun script(command: Command): String =
        command.args.filterIndexed { i, _ -> i > 0 && command.args[i - 1] == "-e" }.joinToString("\n")

    private fun single(result: BuildResult): Command = assertIs<BuildResult.Ok>(result).commands.single()

    @Test
    fun `the builder delegates meeting actions here`() {
        val zoomMute = Action.Meeting(MeetingCommand.ToggleMute, MeetingApp.Zoom)
        assertEquals(MeetingCommands.build(zoomMute, Platform.Mac), builder.build(zoomMute, Platform.Mac))
        assertEquals(
            BuildResult.Unavailable(ReferenceCommandBuilder.UNSUPPORTED_PLATFORM),
            MeetingCommands.build(Action.Meeting(MeetingCommand.Leave), Platform.Unsupported),
        )
    }

    @Test
    fun `macOS Zoom brings Zoom forward only if it is running, then sends cmd-shift-A`() {
        val text = script(single(MeetingCommands.build(Action.Meeting(MeetingCommand.ToggleMute, MeetingApp.Zoom), Platform.Mac)))
        assertTrue("if (not mdDone) and mdRunning(\"zoom.us\") then" in text)
        assertTrue("tell application \"System Events\" to keystroke \"a\" using {command down, shift down}" in text)
        assertTrue("return application appName is running" in text)
        assertFalse("mdRunning(\"Microsoft Teams" in text)
        assertTrue("error \"${MeetingCommands.NO_MEETING_APP}\"" in text)
        assertFalse(Regex("\\bopen\\b|launch").containsMatchIn(text), "never starts an app")
    }

    @Test
    fun `macOS with no app tries Zoom, then Teams, each with its own shortcut`() {
        val text = script(single(MeetingCommands.build(Action.Meeting(MeetingCommand.ToggleVideo), Platform.Mac)))
        val zoom = text.indexOf("\"zoom.us\"")
        val teams = text.indexOf("\"Microsoft Teams\"")
        assertTrue(zoom > 0 && teams > zoom)
        assertTrue("keystroke \"v\" using {command down, shift down}" in text)
        assertTrue("keystroke \"o\" using {command down, shift down}" in text)
    }

    @Test
    fun `Meet sends the shortcut to the frontmost window and has no leave`() {
        val mac = single(MeetingCommands.build(Action.Meeting(MeetingCommand.RaiseHand, MeetingApp.Meet), Platform.Mac))
        assertTrue("keystroke \"h\" using {control down, command down}" in script(mac))
        val windows = single(MeetingCommands.build(Action.Meeting(MeetingCommand.ToggleMute, MeetingApp.Meet), Platform.Windows))
        assertEquals("^d", windows.env["MD_KEYS"])
        val leave = MeetingCommands.build(Action.Meeting(MeetingCommand.Leave, MeetingApp.Meet), Platform.Mac)
        assertTrue(assertIs<BuildResult.Unavailable>(leave).message.startsWith(ReferenceCommandBuilder.NOT_AVAILABLE))
    }

    @Test
    fun `Windows runs one PowerShell script with the targets as JSON in the env`() {
        val command = single(MeetingCommands.build(Action.Meeting(MeetingCommand.Leave), Platform.Windows))
        assertEquals("powershell.exe", command.file)
        assertEquals(
            Json.parseToJsonElement("""[{"p":["Zoom"],"k":"%q"},{"p":["ms-teams","Teams"],"k":"^+h"}]"""),
            Json.parseToJsonElement(command.env.getValue("MD_TARGETS")),
        )
        assertEquals("""[{"p":["Zoom"],"k":"%q"},{"p":["ms-teams","Teams"],"k":"^+h"}]""", command.env["MD_TARGETS"], "JSON.stringify form")
        assertFalse(Regex("ms-teams|%q|\\^\\+h").containsMatchIn(command.args.joinToString(" ")), "values are not in the script")
        assertEquals(HelperScripts.WINDOWS_MEETING_PS, PowerShell.scriptOf(command), "the reference script, as -EncodedCommand")
        val teams = single(MeetingCommands.build(Action.Meeting(MeetingCommand.RaiseHand, MeetingApp.Teams), Platform.Windows))
        assertTrue("\"k\":\"^+k\"" in teams.env.getValue("MD_TARGETS"))
    }

    @Test
    fun `every listed shortcut is a valid hotkey on its platform`() {
        for ((app, perPlatform) in MeetingCommands.SHORTCUTS) {
            for ((platform, shortcuts) in perPlatform) {
                for ((command, keys) in shortcuts) {
                    assertIs<BuildResult.Ok>(builder.build(Action.Hotkey(keys), platform), "$app $platform $command")
                }
            }
        }
    }
}
