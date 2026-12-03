package dev.youdroid.mobideck.desktop.server.actions

/**
 * The constant helper scripts, shipped as resources under `mobideck/scripts/`. They are the
 * reference companion's script constants byte for byte (exported from desktop-companion/src:
 * `MAC_TYPE_TEXT_JXA`, `MAC_MEDIA_KEY_JXA` in actions/build-commands.ts, `MAC_INPUT_HELPER_JXA`
 * in remote-input/mac-helper.ts, `WINDOWS_INPUT_HELPER_PS` in remote-input/windows-helper.ts and
 * `WINDOWS_MEETING_SCRIPT` in live/meeting.ts). Script text is never assembled from user data:
 * values reach the scripts through environment variables or stdin.
 *
 * desktop-companion/src/helper-scripts-sync.test.ts (run by `npm test`) fails when a resource and
 * its TypeScript constant differ, so a fix to one cannot ship in only one companion.
 */
object HelperScripts {
    val MAC_TYPE_TEXT_JXA: String by lazy { load("mac-type-text.js") }
    val MAC_MEDIA_KEY_JXA: String by lazy { load("mac-media-key.js") }
    val MAC_INPUT_HELPER_JXA: String by lazy { load("mac-input-helper.js") }
    val WINDOWS_INPUT_HELPER_PS: String by lazy { load("windows-input-helper.ps1") }
    val WINDOWS_MEETING_PS: String by lazy { load("windows-meeting.ps1") }

    // Phase 7 (WIN-EDGES): the other Windows constants live in `windows/WindowsScripts.kt`
    // (`mobideck/scripts/windows-*.ps1`, also checked by helper-scripts-sync.test.ts) as
    // `PowerShellScript`s, so they can only start through `PowerShell.command` (-EncodedCommand).

    private fun load(name: String): String {
        val stream = requireNotNull(HelperScripts::class.java.getResourceAsStream("/mobideck/scripts/$name")) {
            "missing helper script resource $name"
        }
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
