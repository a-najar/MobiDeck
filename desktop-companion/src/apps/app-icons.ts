// Small icons for the app picker, many per process. On macOS, Electron's app.getFileIcon returns
// a generic 32 px placeholder for .app bundles (and size "large" is unsupported there), so we use
// the same AppKit call as the key-image extractor (NSWorkspace.iconForFile), batched: one
// osascript run converts a whole page of visible rows (~30 apps in well under a second).
//
// Same security invariant as images/platform-commands.ts: the script is a constant; the paths
// travel in an environment variable, never inside script source.

import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { Command } from '../actions/types.ts';
import type { CommandRunner } from '../images/resolver.ts';
import { runImageCommand } from '../images/resolver.ts';
import { hasPngSignature } from '../images/png.ts';

/** Point size of a picker icon; on a Retina screen AppKit renders it at 2× (128 px). */
export const PICKER_ICON_SIDE = 64;
export const MAX_ICON_BATCH = 48;

/** MD_APPS: newline-separated bundle paths; writes <MD_OUT_DIR>/<index>.png for each one found. */
export const MAC_BATCH_ICON_JXA = `ObjC.import('AppKit');
function run() {
  var env = $.NSProcessInfo.processInfo.environment;
  var list = ObjC.unwrap(env.objectForKey('MD_APPS')).split('\\n');
  var outDir = ObjC.unwrap(env.objectForKey('MD_OUT_DIR'));
  var ws = $.NSWorkspace.sharedWorkspace;
  var fm = $.NSFileManager.defaultManager;
  for (var i = 0; i < list.length; i++) {
    var path = list[i];
    if (!path || !fm.fileExistsAtPath(path)) continue;
    var icon = ws.iconForFile($(path).stringByResolvingSymlinksInPath); // no alias badge
    icon.size = $.NSMakeSize(${PICKER_ICON_SIDE}, ${PICKER_ICON_SIDE});
    var cg = icon.CGImageForProposedRectContextHints($.NSMakeRect(0, 0, ${PICKER_ICON_SIDE}, ${PICKER_ICON_SIDE}), undefined, undefined);
    if (!cg) continue;
    var rep = $.NSBitmapImageRep.alloc.initWithCGImage(cg);
    var png = rep.representationUsingTypeProperties($.NSBitmapImageFileTypePNG, $.NSDictionary.dictionary);
    png.writeToFileAtomically(outDir + '/' + i + '.png', true);
  }
  return '';
}`;

/** PURE: the one process that extracts icons for `paths` into `outDir`. */
export function macBatchIconCommand(paths: readonly string[], outDir: string): Command {
  if (paths.some((p) => p.includes('\n'))) throw new Error('paths must not contain newlines');
  return { file: '/usr/bin/osascript', args: ['-l', 'JavaScript', '-e', MAC_BATCH_ICON_JXA], env: { MD_APPS: paths.join('\n'), MD_OUT_DIR: outDir } };
}

export interface IconFs {
  makeTempDir(): Promise<string>;
  read(path: string): Promise<Buffer | undefined>;
  remove(dir: string): Promise<void>;
}

const nodeIconFs: IconFs = {
  makeTempDir: () => mkdtemp(join(tmpdir(), 'mobideck-icons-')),
  async read(path) {
    try {
      return await readFile(path);
    } catch {
      return undefined;
    }
  },
  remove: (dir) => rm(dir, { recursive: true, force: true }),
};

/** path → PNG bytes for the ones that worked (missing or failed icons are simply absent). */
export async function loadMacIcons(paths: readonly string[], run: CommandRunner = runImageCommand, fs: IconFs = nodeIconFs): Promise<Map<string, Buffer>> {
  const icons = new Map<string, Buffer>();
  const usable = paths.filter((p) => p.startsWith('/') && !p.includes('\n')).slice(0, MAX_ICON_BATCH);
  if (usable.length === 0) return icons;
  const dir = await fs.makeTempDir();
  try {
    try {
      await run(macBatchIconCommand(usable, dir));
    } catch {
      // Partial output is still useful: the script writes each icon as it goes.
    }
    for (const [index, path] of usable.entries()) {
      const png = await fs.read(join(dir, `${index}.png`));
      if (png && hasPngSignature(png)) icons.set(path, png);
    }
  } finally {
    await fs.remove(dir);
  }
  return icons;
}
