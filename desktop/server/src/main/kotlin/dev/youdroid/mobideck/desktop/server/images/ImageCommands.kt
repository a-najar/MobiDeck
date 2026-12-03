package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.nio.file.Path

// The exact processes that turn an image source into a PNG file. PURE: nothing runs here.
// Reference: desktop-companion/src/images/platform-commands.ts (the scripts are byte-for-byte the same).
//
// Security invariant (same as the action command builder): every script below is a constant. User
// values — file paths and app names — travel only as environment variables or as separate argv
// entries; they are never spliced into script source.

private const val OSASCRIPT = "/usr/bin/osascript"
private const val SIPS = "/usr/bin/sips"
private const val POWERSHELL = "powershell.exe"
private val POWERSHELL_FLAGS = listOf("-NoProfile", "-NonInteractive", "-Command")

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

private const val WINDOWS_PRELUDE = "\$ErrorActionPreference = 'Stop'; Add-Type -AssemblyName System.Drawing;"

// Scale into a ≤256×256 bitmap (never upscaling) and save as PNG. Expects $src to be an Image.
private val WINDOWS_SAVE_SCALED = """
try {
  ${'$'}scale = [Math]::Min(1.0, [Math]::Min($MAX_IMAGE_SIDE.0 / ${'$'}src.Width, $MAX_IMAGE_SIDE.0 / ${'$'}src.Height));
  ${'$'}w = [Math]::Max(1, [int][Math]::Round(${'$'}src.Width * ${'$'}scale));
  ${'$'}h = [Math]::Max(1, [int][Math]::Round(${'$'}src.Height * ${'$'}scale));
  ${'$'}bmp = New-Object System.Drawing.Bitmap ${'$'}w, ${'$'}h;
  ${'$'}g = [System.Drawing.Graphics]::FromImage(${'$'}bmp);
  ${'$'}g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic;
  ${'$'}g.DrawImage(${'$'}src, 0, 0, ${'$'}w, ${'$'}h);
  ${'$'}g.Dispose();
  ${'$'}bmp.Save(${'$'}env:MD_OUT, [System.Drawing.Imaging.ImageFormat]::Png);
  ${'$'}bmp.Dispose();
} finally { ${'$'}src.Dispose() }"""

/**
 * Windows app icon: MD_APP is an exe path, or a name found via the "App Paths" registry keys or
 * Get-Command (PATH). ExtractAssociatedIcon only yields the 32×32 icon, as in the reference.
 */
val WINDOWS_APP_ICON_SCRIPT = """$WINDOWS_PRELUDE
${'$'}p = ${'$'}env:MD_APP;
if (-not ([System.IO.Path]::IsPathRooted(${'$'}p) -and (Test-Path -LiteralPath ${'$'}p -PathType Leaf))) {
  ${'$'}exe = if (${'$'}p.ToLower().EndsWith('.exe')) { ${'$'}p } else { ${'$'}p + '.exe' };
  ${'$'}found = ${'$'}null;
  foreach (${'$'}root in @('HKCU:', 'HKLM:')) {
    ${'$'}key = Join-Path (${'$'}root + '\SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths') ${'$'}exe;
    if (-not ${'$'}found -and (Test-Path -LiteralPath ${'$'}key)) { ${'$'}found = (Get-Item -LiteralPath ${'$'}key).GetValue('') }
  }
  if (-not ${'$'}found) { ${'$'}found = (Get-Command -Name ${'$'}p -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source }
  ${'$'}p = ${'$'}found.Trim('"');
}
${'$'}src = ([System.Drawing.Icon]::ExtractAssociatedIcon(${'$'}p)).ToBitmap();
$WINDOWS_SAVE_SCALED"""

val WINDOWS_FILE_SCRIPT = """$WINDOWS_PRELUDE
${'$'}src = [System.Drawing.Image]::FromFile(${'$'}env:MD_IN);
$WINDOWS_SAVE_SCALED"""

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
        Platform.Windows -> when (source) {
            is ImageSource.File ->
                ImageCommands(listOf(Command(POWERSHELL, POWERSHELL_FLAGS + WINDOWS_FILE_SCRIPT, mapOf("MD_IN" to source.path, "MD_OUT" to output.toString()))), output)
            is ImageSource.App ->
                ImageCommands(listOf(Command(POWERSHELL, POWERSHELL_FLAGS + WINDOWS_APP_ICON_SCRIPT, mapOf("MD_APP" to source.app, "MD_OUT" to output.toString()))), output)
        }
        Platform.Unsupported -> null
    }
}
