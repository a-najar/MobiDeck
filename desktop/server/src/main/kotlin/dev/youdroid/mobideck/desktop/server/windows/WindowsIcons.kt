package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import java.nio.file.Path

/**
 * Key pictures on Windows (images/platform-commands.ts): one PowerShell process (System.Drawing)
 * scales a picture file, or an app's icon, into a PNG of at most 256 px at [output]. The app is an
 * exe path, a Start menu `.lnk`, or a name found through the "App Paths" registry keys or PATH;
 * `ExtractAssociatedIcon` only yields the 32×32 icon, as in the reference. Paths and names travel in
 * `MD_IN` / `MD_APP` / `MD_OUT`. PURE: the command only (`ProcessImageLoader` runs it).
 */
object WindowsIcons {
    fun command(source: ImageSource, output: Path): Command = when (source) {
        is ImageSource.File -> PowerShell.command(WindowsScripts.IMAGE_FILE, mapOf("MD_IN" to source.path, "MD_OUT" to output.toString()))
        is ImageSource.App -> PowerShell.command(WindowsScripts.APP_ICON, mapOf("MD_APP" to source.app, "MD_OUT" to output.toString()))
    }
}
