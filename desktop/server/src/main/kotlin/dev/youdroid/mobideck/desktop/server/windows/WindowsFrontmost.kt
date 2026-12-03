package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command

/**
 * The foreground app on Windows (strip/frontmost.ts): one long-running PowerShell loop reads
 * `GetForegroundWindow` → its process every 700 ms and prints `{name, exe, path, pid}` only when it
 * changes; it ends when MobiDeck's pid (`MD_PARENT_PID`) is gone. The line parser is shared with
 * macOS (`FrontmostScripts.parseFrontmostLine`). PURE: the command only.
 */
object WindowsFrontmost {
    fun command(parentEnv: Map<String, String>): Command = PowerShell.command(WindowsScripts.FRONTMOST, parentEnv)
}
