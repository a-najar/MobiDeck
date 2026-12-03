package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command

/**
 * Volume (Core Audio) and brightness (WMI, laptop panels only) on Windows: strip/levels.ts. The
 * monitor is one long-running PowerShell loop (a JSON line per change, ends when MobiDeck's pid in
 * `MD_PARENT_PID` is gone); each applied value is one short process. PURE: commands only. The value
 * strings are formatted by `LevelScripts` (shared with macOS), so they are digits and a dot only.
 */
object WindowsLevels {
    fun monitorCommand(parentEnv: Map<String, String>): Command = PowerShell.command(WindowsScripts.LEVELS, parentEnv)

    /** [value] is `0.0000`..`1.0000` (invariant culture: the script parses it with InvariantCulture). */
    fun setVolumeCommand(value: String): Command = PowerShell.command(WindowsScripts.SET_VOLUME, mapOf("MD_VALUE" to value))

    /** [percent] is `0`..`100`. */
    fun setBrightnessCommand(percent: String): Command = PowerShell.command(WindowsScripts.SET_BRIGHTNESS, mapOf("MD_VALUE" to percent))
}
