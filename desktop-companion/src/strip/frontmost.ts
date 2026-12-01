// Which app is frontmost on this computer, so the strip's app region can follow it.
//
// macOS: one long-running `osascript -l JavaScript` loop asks NSWorkspace every ~700 ms (spinning
// the run loop so NSWorkspace sees app switches) and prints a JSON line only when it changes.
// Windows: one long-running PowerShell loop reads GetForegroundWindow → process (UNTESTED).
// Scripts are constants; nothing user-supplied is ever spliced into them.

import type { Command, Platform } from '../actions/types.ts';
import { JXA_PARENT_WATCH, POWERSHELL_PARENT_GONE, createLineWatcher, parentEnv, spawnLines } from './line-process.ts';
import type { LineSpawner } from './line-process.ts';

export interface FrontmostApp {
  /** Display name ("Safari"; on Windows the file description or process name). */
  name: string;
  /** macOS bundle identifier. */
  bundleId?: string;
  /** macOS .app path or Windows .exe path (used for the app's icon). */
  path?: string;
  /** Windows process name without ".exe". */
  exe?: string;
  pid?: number;
}

export interface FrontmostSource {
  /** Starts watching; `onChange` gets each new frontmost app (never the same one twice in a row). */
  start(onChange: (app: FrontmostApp) => void): void;
  stop(): void;
}

export const POLL_INTERVAL_S = 0.7;

export const MAC_FRONTMOST_JXA = `ObjC.import('AppKit');
${JXA_PARENT_WATCH}
function run() {
  var out = $.NSFileHandle.fileHandleWithStandardOutput;
  var last = '';
  while (!mdParentGone()) {
    var line = '';
    var a = $.NSWorkspace.sharedWorkspace.frontmostApplication;
    if (a && !a.isNil()) {
      line = JSON.stringify({
        name: ObjC.unwrap(a.localizedName) || '',
        bundleId: ObjC.unwrap(a.bundleIdentifier) || '',
        path: a.bundleURL.isNil() ? '' : (ObjC.unwrap(a.bundleURL.path) || ''),
        pid: a.processIdentifier
      });
    }
    if (line !== last) {
      last = line;
      if (line) out.writeData($(line + '\\n').dataUsingEncoding($.NSUTF8StringEncoding));
    }
    $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(${POLL_INTERVAL_S}));
  }
}`;

export const WINDOWS_FRONTMOST_SCRIPT = `$ErrorActionPreference = 'SilentlyContinue';
Add-Type @'
using System; using System.Runtime.InteropServices;
public static class MdFg {
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
}
'@;
$last = '';
while (-not ${POWERSHELL_PARENT_GONE}) {
  $line = '';
  $h = [MdFg]::GetForegroundWindow();
  if ($h -ne [IntPtr]::Zero) {
    $fgPid = 0; [void][MdFg]::GetWindowThreadProcessId($h, [ref]$fgPid);
    $p = Get-Process -Id $fgPid;
    if ($p) {
      $desc = $p.Description; if (-not $desc) { $desc = $p.ProcessName }
      $line = (@{ name = $desc; exe = $p.ProcessName; path = $p.Path; pid = $p.Id } | ConvertTo-Json -Compress);
    }
  }
  if ($line -and $line -ne $last) { $last = $line; [Console]::Out.WriteLine($line); [Console]::Out.Flush() }
  Start-Sleep -Milliseconds ${Math.round(POLL_INTERVAL_S * 1000)};
}`;

export function frontmostCommand(platform: Platform): Command | undefined {
  if (platform === 'mac') return { file: '/usr/bin/osascript', args: ['-l', 'JavaScript', '-e', MAC_FRONTMOST_JXA], env: {} };
  if (platform === 'windows') return { file: 'powershell.exe', args: ['-NoProfile', '-NonInteractive', '-Command', WINDOWS_FRONTMOST_SCRIPT], env: parentEnv() };
  return undefined;
}

const str = (value: unknown, max = 1024): string | undefined => (typeof value === 'string' && value.length > 0 && value.length <= max ? value : undefined);

/** One helper line → app, or undefined for anything malformed. */
export function parseFrontmostLine(line: string): FrontmostApp | undefined {
  let data: unknown;
  try {
    data = JSON.parse(line);
  } catch {
    return undefined;
  }
  if (typeof data !== 'object' || data === null) return undefined;
  const r = data as Record<string, unknown>;
  const exe = str(r['exe'], 256);
  const name = str(r['name'], 256) ?? exe;
  if (!name) return undefined;
  const app: FrontmostApp = { name };
  const bundleId = str(r['bundleId'], 256);
  const path = str(r['path']);
  if (bundleId) app.bundleId = bundleId;
  if (path) app.path = path;
  if (exe) app.exe = exe;
  if (typeof r['pid'] === 'number' && Number.isInteger(r['pid'])) app.pid = r['pid'];
  return app;
}

export function sameApp(a: FrontmostApp | null | undefined, b: FrontmostApp | null | undefined): boolean {
  if (!a || !b) return a === b;
  return a.name === b.name && a.bundleId === b.bundleId && a.path === b.path && a.exe === b.exe;
}

/** The bundle id of the packaged MobiDeck app (package.json build.appId). */
export const MOBIDECK_BUNDLE_ID = 'dev.youdroid.mobideck.companion';

/** True for MobiDeck's own window: switching to it must not change the phone's strip. */
export function isSelf(app: FrontmostApp, ownPid: number = process.pid): boolean {
  return app.pid === ownPid || app.bundleId === MOBIDECK_BUNDLE_ID;
}

export interface FrontmostSourceOptions {
  platform: Platform;
  logger: { warn(message: string): void };
  spawner?: LineSpawner;
  ignore?: (app: FrontmostApp) => boolean;
}

/** A process-backed source; undefined on platforms without one. */
export function createFrontmostSource(options: FrontmostSourceOptions): FrontmostSource | undefined {
  const command = frontmostCommand(options.platform);
  if (!command) return undefined;
  const ignore = options.ignore ?? ((app: FrontmostApp) => isSelf(app));
  let listener: ((app: FrontmostApp) => void) | undefined;
  let last: FrontmostApp | undefined;
  const watcher = createLineWatcher({
    command,
    spawner: options.spawner ?? spawnLines,
    logger: options.logger,
    name: 'Frontmost-app watcher',
    onLine(line) {
      const app = parseFrontmostLine(line);
      if (!app || ignore(app) || sameApp(app, last)) return;
      last = app;
      listener?.(app);
    },
  });
  return {
    start(onChange) {
      listener = onChange;
      watcher.start();
    },
    stop() {
      watcher.stop();
      listener = undefined;
      // Keep `last`: a restart reporting the same app shouldn't re-emit it.
    },
  };
}
