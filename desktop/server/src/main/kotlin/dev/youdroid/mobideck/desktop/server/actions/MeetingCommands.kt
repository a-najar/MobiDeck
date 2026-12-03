package dev.youdroid.mobideck.desktop.server.actions

import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.windows.WindowsCommands
import dev.youdroid.mobideck.desktop.server.windows.WindowsScripts
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * v1.4 meeting controls (Zoom / Microsoft Teams / Google Meet), from each app's documented
 * keyboard shortcuts. Reference: desktop-companion/src/live/meeting.ts (command building only; the
 * Zoom menu state reader belongs to live keys, phase 3).
 *
 * Zoom and Teams are desktop apps: the command brings the app forward first — only if it is
 * already running, never launching it — then sends the shortcut. Meet runs in a browser tab, so
 * its shortcuts go to the frontmost window. With no app on the action, Zoom then Teams is tried.
 */
object MeetingCommands {
    const val NO_MEETING_APP = "No Zoom or Microsoft Teams meeting app is running"

    val SHORTCUTS: Map<MeetingApp, Map<Platform, Map<MeetingCommand, List<String>>>> = mapOf(
        MeetingApp.Zoom to mapOf(
            Platform.Mac to shortcuts(listOf("cmd", "shift", "a"), listOf("cmd", "shift", "v"), listOf("alt", "y"), listOf("cmd", "w")),
            Platform.Windows to shortcuts(listOf("alt", "a"), listOf("alt", "v"), listOf("alt", "y"), listOf("alt", "q")),
        ),
        MeetingApp.Teams to mapOf(
            Platform.Mac to shortcuts(
                listOf("cmd", "shift", "m"), listOf("cmd", "shift", "o"), listOf("cmd", "shift", "k"), listOf("cmd", "shift", "h"),
            ),
            Platform.Windows to shortcuts(
                listOf("ctrl", "shift", "m"), listOf("ctrl", "shift", "o"), listOf("ctrl", "shift", "k"), listOf("ctrl", "shift", "h"),
            ),
        ),
        MeetingApp.Meet to mapOf(
            Platform.Mac to shortcuts(listOf("cmd", "d"), listOf("cmd", "e"), listOf("ctrl", "cmd", "h"), leave = null),
            Platform.Windows to shortcuts(listOf("ctrl", "d"), listOf("ctrl", "e"), listOf("ctrl", "alt", "h"), leave = null),
        ),
    )

    /** Application names (macOS) / process names (Windows) of the desktop meeting apps. Constants. */
    private val MAC_APPS = mapOf(MeetingApp.Zoom to listOf("zoom.us"), MeetingApp.Teams to listOf("Microsoft Teams", "Microsoft Teams classic"))
    private val WINDOWS_PROCESSES = mapOf(MeetingApp.Zoom to listOf("Zoom"), MeetingApp.Teams to listOf("ms-teams", "Teams"))

    /** Desktop apps tried, in order, when the action names none. */
    private val AUTO_APPS = listOf(MeetingApp.Zoom, MeetingApp.Teams)

    private val MAC_HELPERS = listOf(
        "on mdRunning(appName)",
        "try",
        "return application appName is running",
        "on error",
        "return false",
        "end try",
        "end mdRunning",
        "on mdFront(appName)",
        "tell application appName to activate",
        "delay 0.25",
        "end mdFront",
        "set mdDone to false",
    )

    /** PURE: the processes a meeting action runs. */
    fun build(action: Action.Meeting, platform: Platform): BuildResult {
        if (platform == Platform.Unsupported) return BuildResult.Unavailable(ReferenceCommandBuilder.UNSUPPORTED_PLATFORM)
        if (action.app == MeetingApp.Meet) return buildMeet(action.command, platform)
        val apps = action.app?.let(::listOf) ?: AUTO_APPS
        return if (platform == Platform.Mac) buildMac(action.command, apps) else buildWindows(action.command, apps)
    }

    private fun buildMeet(command: MeetingCommand, platform: Platform): BuildResult {
        val keys = SHORTCUTS.getValue(MeetingApp.Meet).getValue(platform)[command]
            ?: return BuildResult.Unavailable("${ReferenceCommandBuilder.NOT_AVAILABLE}: Google Meet has no shortcut to leave a call")
        return ReferenceCommandBuilder().build(Action.Hotkey(keys), platform)
    }

    private fun buildMac(command: MeetingCommand, apps: List<MeetingApp>): BuildResult {
        val lines = MAC_HELPERS.toMutableList()
        for (app in apps) {
            val keys = SHORTCUTS.getValue(app).getValue(Platform.Mac)[command] ?: continue
            val keystroke = (MacCommands.keystrokeLine(keys) as? Leaf.Built)?.command?.args?.get(1) ?: continue
            for (name in MAC_APPS[app].orEmpty()) {
                lines += listOf("if (not mdDone) and mdRunning(\"$name\") then", "mdFront(\"$name\")", keystroke, "set mdDone to true", "end if")
            }
        }
        lines += "if not mdDone then error \"$NO_MEETING_APP\""
        return BuildResult.Ok(listOf(osascript(lines)))
    }

    private fun buildWindows(command: MeetingCommand, apps: List<MeetingApp>): BuildResult {
        val targets = buildJsonArray {
            for (app in apps) {
                val keys = SHORTCUTS.getValue(app).getValue(Platform.Windows)[command] ?: continue
                val sendKeys = WindowsCommands.sendKeys(keys) ?: continue
                add(buildJsonObject {
                    put("p", JsonArray(WINDOWS_PROCESSES[app].orEmpty().map(::JsonPrimitive)))
                    put("k", sendKeys)
                })
            }
        }
        if (targets.isEmpty()) return BuildResult.Unavailable(ReferenceCommandBuilder.NOT_AVAILABLE)
        return BuildResult.Ok(listOf(PowerShell.command(WindowsScripts.MEETING, mapOf("MD_TARGETS" to targets.toString()))))
    }

    private fun shortcuts(mute: List<String>, video: List<String>, hand: List<String>, leave: List<String>?) = buildMap {
        put(MeetingCommand.ToggleMute, mute)
        put(MeetingCommand.ToggleVideo, video)
        put(MeetingCommand.RaiseHand, hand)
        leave?.let { put(MeetingCommand.Leave, it) }
    }
}
