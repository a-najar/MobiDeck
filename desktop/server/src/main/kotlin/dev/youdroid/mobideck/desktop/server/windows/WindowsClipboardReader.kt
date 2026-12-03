package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.AwtClipboard
import dev.youdroid.mobideck.desktop.server.clipboard.Clipboard
import dev.youdroid.mobideck.desktop.server.clipboard.OsClipboardReader
import dev.youdroid.mobideck.desktop.server.clipboard.SystemClipboard

/**
 * Clipboard history on Windows (clipboard/os-reader.ts): every poll is one short `-STA` PowerShell
 * process (WinForms needs a single-threaded apartment) that prints one JSON object. It skips the
 * formats password managers set to stay out of history (`ExcludeClipboardContentFromMonitorProcessing`,
 * …) and only ever reads: no SetText / Clear. Windows has no change count, so the history compares
 * by text, as in the reference. The cap (`MD_MAX`) travels in the environment.
 */
object WindowsClipboardReader {
    fun command(maxTextChars: Int): Command = PowerShell.command(WindowsScripts.CLIPBOARD, mapOf("MD_MAX" to maxTextChars.toString()), sta = true)

    /** The history reader over [process] (a fresh `powershell.exe -STA` per poll, every 2 s while a phone watches). */
    fun reader(process: WindowsProcess = SystemWindowsProcess): OsClipboardReader = OsClipboardReader(Platform.Windows, WindowsCaptureRunner(process))

    /** The companion's clipboard on Windows: history through [reader], the relay's read / write through [transfer] (AWT). */
    fun clipboard(process: WindowsProcess = SystemWindowsProcess, transfer: Clipboard = AwtClipboard()): SystemClipboard =
        SystemClipboard(reader(process), transfer)
}
