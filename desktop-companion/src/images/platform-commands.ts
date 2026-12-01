// The exact processes that turn an image source into a PNG file. PURE: nothing runs here.
//
// Security invariant (same as actions/build-commands.ts): every script below is a constant.
// User values — file paths and app names — travel only as environment variables or as
// separate argv entries; they are never spliced into script source.

import { join } from 'node:path';
import type { Command } from '../actions/types.ts';
import type { ImageSource } from './source.ts';
import { MAX_IMAGE_SIDE } from './png.ts';

const OSASCRIPT = '/usr/bin/osascript';
const SIPS = '/usr/bin/sips';
const POWERSHELL = 'powershell.exe';
const POWERSHELL_FLAGS = ['-NoProfile', '-NonInteractive', '-Command'];

/**
 * JXA: resolve an app name with NSWorkspace (or take the given .app path), ask for its icon and
 * write it as PNG. Reads MD_APP / MD_OUT through NSProcessInfo so non-ASCII names survive.
 */
export const MAC_APP_ICON_JXA = `ObjC.import('AppKit');
function run() {
  var env = $.NSProcessInfo.processInfo.environment;
  var app = ObjC.unwrap(env.objectForKey('MD_APP'));
  var out = ObjC.unwrap(env.objectForKey('MD_OUT'));
  var ws = $.NSWorkspace.sharedWorkspace;
  var path = app;
  if (app.charAt(0) !== '/') {
    path = ObjC.unwrap(ws.fullPathForApplication(app));
    if (!path) throw new Error('Application not found: ' + app);
  }
  if (!$.NSFileManager.defaultManager.fileExistsAtPath(path)) throw new Error('Application not found: ' + app);
  // Resolve symlinks (/Applications/Safari.app → Cryptex) so the icon has no alias badge.
  var icon = ws.iconForFile($(path).stringByResolvingSymlinksInPath);
  icon.size = $.NSMakeSize(${MAX_IMAGE_SIDE}, ${MAX_IMAGE_SIDE});
  var cg = icon.CGImageForProposedRectContextHints(undefined, undefined, undefined);
  if (!cg) throw new Error('No icon for ' + app);
  var rep = $.NSBitmapImageRep.alloc.initWithCGImage(cg);
  var png = rep.representationUsingTypeProperties($.NSBitmapImageFileTypePNG, $.NSDictionary.dictionary);
  if (!png.writeToFileAtomically(out, true)) throw new Error('Could not write the icon');
  return '';
}`;

const WINDOWS_PRELUDE = "$ErrorActionPreference = 'Stop'; Add-Type -AssemblyName System.Drawing;";

// Scale into a ≤256×256 bitmap (never upscaling) and save as PNG. Expects $src to be an Image.
const WINDOWS_SAVE_SCALED = `
try {
  $scale = [Math]::Min(1.0, [Math]::Min(${MAX_IMAGE_SIDE}.0 / $src.Width, ${MAX_IMAGE_SIDE}.0 / $src.Height));
  $w = [Math]::Max(1, [int][Math]::Round($src.Width * $scale));
  $h = [Math]::Max(1, [int][Math]::Round($src.Height * $scale));
  $bmp = New-Object System.Drawing.Bitmap $w, $h;
  $g = [System.Drawing.Graphics]::FromImage($bmp);
  $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic;
  $g.DrawImage($src, 0, 0, $w, $h);
  $g.Dispose();
  $bmp.Save($env:MD_OUT, [System.Drawing.Imaging.ImageFormat]::Png);
  $bmp.Dispose();
} finally { $src.Dispose() }`;

/**
 * Windows app icon: MD_APP is an exe path, or a name found via the "App Paths" registry keys
 * (what Start-Process uses for e.g. "chrome") or Get-Command (PATH, e.g. "notepad").
 * ExtractAssociatedIcon only yields the 32×32 icon — simple, and good enough for v1.1.
 */
export const WINDOWS_APP_ICON_SCRIPT = `${WINDOWS_PRELUDE}
$p = $env:MD_APP;
if (-not ([System.IO.Path]::IsPathRooted($p) -and (Test-Path -LiteralPath $p -PathType Leaf))) {
  $exe = if ($p.ToLower().EndsWith('.exe')) { $p } else { $p + '.exe' };
  $found = $null;
  foreach ($root in @('HKCU:', 'HKLM:')) {
    $key = Join-Path ($root + '\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths') $exe;
    if (-not $found -and (Test-Path -LiteralPath $key)) { $found = (Get-Item -LiteralPath $key).GetValue('') }
  }
  if (-not $found) { $found = (Get-Command -Name $p -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source }
  $p = $found.Trim('"');
}
$src = ([System.Drawing.Icon]::ExtractAssociatedIcon($p)).ToBitmap();
${WINDOWS_SAVE_SCALED}`;

export const WINDOWS_FILE_SCRIPT = `${WINDOWS_PRELUDE}
$src = [System.Drawing.Image]::FromFile($env:MD_IN);
${WINDOWS_SAVE_SCALED}`;

export interface ImageCommands {
  commands: Command[];
  /** Where the final PNG ends up. */
  output: string;
}

/**
 * Commands that write a normalized PNG (≤256 px) of `source` into `workDir` (a private temp
 * dir the caller creates and deletes). Undefined on platforms without image support.
 */
export function imageCommands(source: ImageSource, platform: 'mac' | 'windows' | 'unsupported', workDir: string): ImageCommands | undefined {
  const output = join(workDir, 'image.png');
  if (platform === 'mac') {
    if (source.kind === 'file') {
      // `source.path` is always absolute (see resolveUserPath), so it can't be read as a flag.
      return { output, commands: [{ file: SIPS, args: ['-s', 'format', 'png', '-Z', String(MAX_IMAGE_SIDE), source.path, '--out', output], env: {} }] };
    }
    const raw = join(workDir, 'icon.png');
    return {
      output,
      commands: [
        { file: OSASCRIPT, args: ['-l', 'JavaScript', '-e', MAC_APP_ICON_JXA], env: { MD_APP: source.app, MD_OUT: raw } },
        { file: SIPS, args: ['-Z', String(MAX_IMAGE_SIDE), raw, '--out', output], env: {} },
      ],
    };
  }
  if (platform === 'windows') {
    if (source.kind === 'file') {
      return { output, commands: [{ file: POWERSHELL, args: [...POWERSHELL_FLAGS, WINDOWS_FILE_SCRIPT], env: { MD_IN: source.path, MD_OUT: output } }] };
    }
    return { output, commands: [{ file: POWERSHELL, args: [...POWERSHELL_FLAGS, WINDOWS_APP_ICON_SCRIPT], env: { MD_APP: source.app, MD_OUT: output } }] };
  }
  return undefined;
}
