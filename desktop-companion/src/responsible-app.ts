// Which app macOS will attribute our keystrokes to for the Accessibility permission: the
// "responsible" app, i.e. the first .app bundle up the parent-process chain (Terminal, an IDE,
// or MobiDeck.app itself). Determined once at startup; parsing is pure and unit-tested.

import { execFileSync } from 'node:child_process';

export interface ProcessInfo {
  ppid: number;
  /** Full executable path as printed by `ps -o comm=` on macOS. */
  comm: string;
}

/**
 * The app name for an executable inside a bundle, e.g.
 * "/Applications/Android Studio.app/Contents/MacOS/studio" → "Android Studio". For helpers
 * nested in another bundle ("…/Visual Studio Code.app/…/Code Helper.app/Contents/MacOS/…") the
 * OUTERMOST bundle is the one the user sees in System Settings, so that one wins.
 */
export function appNameFromExecutable(path: string): string | undefined {
  if (!/\.app\/Contents\/MacOS\/[^/]+$/.test(path)) return undefined;
  const match = /^(?:.*?\/)?([^/]+)\.app\//.exec(path);
  return match?.[1] || undefined;
}

/** Parses one line of `ps -o ppid=,comm= -p <pid>`. */
export function parsePsLine(line: string): ProcessInfo | undefined {
  const match = /^\s*(\d+)\s+(.+?)\s*$/.exec(line);
  if (!match) return undefined;
  return { ppid: Number(match[1]), comm: match[2] as string };
}

/**
 * Walks from `selfExecutable` / `startPid` up through parents until an executable lives in a
 * `*.app/Contents/MacOS/` directory. `lookup` returns undefined when the pid is gone.
 */
export function findResponsibleApp(
  selfExecutable: string,
  startPid: number,
  lookup: (pid: number) => ProcessInfo | undefined,
  maxDepth = 32,
): string | undefined {
  const own = appNameFromExecutable(selfExecutable);
  if (own) return own;
  let pid = startPid;
  for (let depth = 0; depth < maxDepth && pid > 1; depth++) {
    const info = lookup(pid);
    if (!info) return undefined;
    const name = appNameFromExecutable(info.comm);
    if (name) return name;
    if (info.ppid === pid) return undefined;
    pid = info.ppid;
  }
  return undefined;
}

function psLookup(pid: number): ProcessInfo | undefined {
  try {
    const out = execFileSync('/bin/ps', ['-o', 'ppid=,comm=', '-p', String(pid)], { encoding: 'utf8', timeout: 2000 });
    return parsePsLine(out.split('\n')[0] ?? '');
  } catch {
    return undefined;
  }
}

/** macOS only; undefined elsewhere or when the chain has no app (e.g. ssh, launchd). */
export function detectResponsibleApp(): string | undefined {
  if (process.platform !== 'darwin') return undefined;
  return findResponsibleApp(process.execPath, process.ppid, psLookup);
}
