package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.windows.WindowsIcons
import dev.youdroid.mobideck.desktop.server.windows.WindowsScripts
import java.nio.file.Path

// The exact processes that turn an image source into a PNG file. PURE: nothing runs here.
// Reference: desktop-companion/src/images/platform-commands.ts (the scripts are byte-for-byte the same).
//
// Security invariant (same as the action command builder): every script below is a constant. User
// values — file paths and app names — travel only as environment variables or as separate argv
// entries; they are never spliced into script source.

private const val OSASCRIPT = "/usr/bin/osascript"
private const val SIPS = "/usr/bin/sips"

/**
 * JXA: resolve an app name with NSWorkspace (or take the given .app path), ask for its icon and write
 * it as PNG. Reads MD_APP / MD_OUT through NSProcessInfo so non-ASCII names survive.
 */
val MAC_APP_ICON_JXA = """ObjC.import('AppKit');
function run() {
  var env = ${'$'}.NSProcessInfo.processInfo.environment;
  var app = ObjC.unwrap(env.objectForKey('MD_APP'));
  var out = ObjC.unwrap(env.objectForKey('MD_OUT'));
  var ws = ${'$'}.NSWorkspace.sharedWorkspace;
  var path = app;
  if (app.charAt(0) !== '/') {
    path = ObjC.unwrap(ws.fullPathForApplication(app));
    if (!path) throw new Error('Application not found: ' + app);
  }
  if (!${'$'}.NSFileManager.defaultManager.fileExistsAtPath(path)) throw new Error('Application not found: ' + app);
  // Resolve symlinks (/Applications/Safari.app → Cryptex) so the icon has no alias badge.
  var icon = ws.iconForFile(${'$'}(path).stringByResolvingSymlinksInPath);
  icon.size = ${'$'}.NSMakeSize($MAX_IMAGE_SIDE, $MAX_IMAGE_SIDE);
  var cg = icon.CGImageForProposedRectContextHints(undefined, undefined, undefined);
  if (!cg) throw new Error('No icon for ' + app);
  var rep = ${'$'}.NSBitmapImageRep.alloc.initWithCGImage(cg);
  var png = rep.representationUsingTypeProperties(${'$'}.NSBitmapImageFileTypePNG, ${'$'}.NSDictionary.dictionary);
  if (!png.writeToFileAtomically(out, true)) throw new Error('Could not write the icon');
  return '';
}"""

/** platform-commands.ts `WINDOWS_APP_ICON_SCRIPT` (the resource; started by [WindowsIcons]). */
val WINDOWS_APP_ICON_SCRIPT: String get() = WindowsScripts.APP_ICON.source

/** platform-commands.ts `WINDOWS_FILE_SCRIPT` (the resource; started by [WindowsIcons]). */
val WINDOWS_FILE_SCRIPT: String get() = WindowsScripts.IMAGE_FILE.source

/** The commands of one conversion and where the final PNG ends up. */
data class ImageCommands(val commands: List<Command>, val output: Path)

/**
 * Commands that write a normalized PNG (≤256 px) of [source] into [workDir] (a private temp dir the
 * caller creates and deletes). Null on platforms without image support.
 */
fun imageCommands(source: ImageSource, platform: Platform, workDir: Path): ImageCommands? {
    val output = workDir.resolve("image.png")
    return when (platform) {
        Platform.Mac -> when (source) {
            // `path` is always absolute (resolveUserPath), so sips can't read it as a flag.
            is ImageSource.File -> ImageCommands(
                listOf(Command(SIPS, listOf("-s", "format", "png", "-Z", MAX_IMAGE_SIDE.toString(), source.path, "--out", output.toString()))),
                output,
            )
            is ImageSource.App -> {
                val raw = workDir.resolve("icon.png")
                ImageCommands(
                    listOf(
                        Command(OSASCRIPT, listOf("-l", "JavaScript", "-e", MAC_APP_ICON_JXA), mapOf("MD_APP" to source.app, "MD_OUT" to raw.toString())),
                        Command(SIPS, listOf("-Z", MAX_IMAGE_SIDE.toString(), raw.toString(), "--out", output.toString())),
                    ),
                    output,
                )
            }
        }
        Platform.Windows -> ImageCommands(listOf(WindowsIcons.command(source, output)), output)
        Platform.Unsupported -> null
    }
}
