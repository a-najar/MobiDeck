package dev.youdroid.mobideck.desktop.server.windows

// Phase 7 (WIN-EDGES): every PowerShell script the Windows edges run. Each resource is the reference
// companion's constant byte for byte (desktop-companion/src/helper-scripts-sync.test.ts fails when one
// drifts); they all start through [PowerShell.command] (`-EncodedCommand`), never `-Command`. Values
// (keys, app names, paths, levels) travel in the environment or on stdin, never in a script.

/** The reference's Windows script constants, loaded once from `mobideck/scripts/windows-*.ps1`. */
object WindowsScripts {
    /** build-commands.ts `WINDOWS_SENDKEYS_SCRIPT`: hotkeys and typed text, the keys in `MD_KEYS`. */
    val SEND_KEYS: PowerShellScript by lazy { PowerShellScript.resource("windows-sendkeys.ps1") }

    /** build-commands.ts `WINDOWS_START_APP_SCRIPT`: `openApp`, the app (exe name or Start menu `.lnk`) in `MD_APP`. */
    val START_APP: PowerShellScript by lazy { PowerShellScript.resource("windows-start-app.ps1") }

    /** remote-input/windows-helper.ts `WINDOWS_INPUT_HELPER_PS`: the long-running SendInput helper (stdin lines). */
    val INPUT_HELPER: PowerShellScript by lazy { PowerShellScript.resource("windows-input-helper.ps1") }

    /** live/meeting.ts `WINDOWS_MEETING_SCRIPT`: Zoom / Teams forward + shortcut, targets in `MD_TARGETS`. */
    val MEETING: PowerShellScript by lazy { PowerShellScript.resource("windows-meeting.ps1") }

    /** strip/levels.ts `WINDOWS_LEVELS_SCRIPT`: volume + brightness monitor, one JSON line per change. */
    val LEVELS: PowerShellScript by lazy { PowerShellScript.resource("windows-levels.ps1") }

    /** strip/levels.ts `WINDOWS_SET_VOLUME`: Core Audio master volume from `MD_VALUE` (0..1, 4 decimals). */
    val SET_VOLUME: PowerShellScript by lazy { PowerShellScript.resource("windows-set-volume.ps1") }

    /** strip/levels.ts `WINDOWS_SET_BRIGHTNESS`: WMI brightness from `MD_VALUE` (0..100). */
    val SET_BRIGHTNESS: PowerShellScript by lazy { PowerShellScript.resource("windows-set-brightness.ps1") }

    /** strip/frontmost.ts `WINDOWS_FRONTMOST_SCRIPT`: foreground window → process, one JSON line per change. */
    val FRONTMOST: PowerShellScript by lazy { PowerShellScript.resource("windows-frontmost.ps1") }

    /** clipboard/os-reader.ts `WINDOWS_CLIPBOARD_SCRIPT`: the history's read-only clipboard reader (`-STA`). */
    val CLIPBOARD: PowerShellScript by lazy { PowerShellScript.resource("windows-clipboard.ps1") }

    /** images/platform-commands.ts `WINDOWS_APP_ICON_SCRIPT`: app icon → PNG (`MD_APP` → `MD_OUT`). */
    val APP_ICON: PowerShellScript by lazy { PowerShellScript.resource("windows-app-icon.ps1") }

    /** images/platform-commands.ts `WINDOWS_FILE_SCRIPT`: picture file → PNG (`MD_IN` → `MD_OUT`). */
    val IMAGE_FILE: PowerShellScript by lazy { PowerShellScript.resource("windows-image-file.ps1") }

    /** live/sources/unread-mail.ts `WINDOWS_OUTLOOK_UNREAD`: classic Outlook's inbox unread count (only if it runs). */
    val OUTLOOK_UNREAD: PowerShellScript by lazy { PowerShellScript.resource("windows-outlook-unread.ps1") }

    /**
     * build-commands.ts media: `(New-Object -ComObject WScript.Shell).SendKeys([char]<vk>)`. The reference
     * builds it from a fixed table of virtual-key codes, so the six scripts are constants here too; any
     * other code is refused (nothing else ever reaches a script).
     */
    fun mediaKey(virtualKey: Int): PowerShellScript {
        require(virtualKey in MEDIA_VIRTUAL_KEYS) { "not a media virtual key: $virtualKey" }
        return PowerShellScript.constant("windows-media-key-$virtualKey", "(New-Object -ComObject WScript.Shell).SendKeys([char]$virtualKey)")
    }

    /**
     * A `shell` action's command, run as PowerShell (build-commands.ts `powershell(action.command)`). The
     * only script that is not ours: it is the user's own profile.json config, never phone input, exactly
     * as `/bin/sh -c` on macOS. The validator caps it at 4,096 chars, well under [PowerShell.MAX_SCRIPT_CHARS].
     */
    fun shellAction(command: String): PowerShellScript = PowerShellScript.constant("shell action", command)

    /** VK_VOLUME_MUTE .. VK_MEDIA_PLAY_PAUSE (WinUser.h). */
    private val MEDIA_VIRTUAL_KEYS = 173..179
}
