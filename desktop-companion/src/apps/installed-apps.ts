// Installed-application discovery for the deck editor's app picker. The filesystem and the one
// external tool (plutil, for binary Info.plists) are injected, so this is unit-tested with fakes.
//
// macOS: .app bundles in the usual Applications folders, one level deep plus one nested folder
// (e.g. /Applications/Adobe X/X.app). Windows: Start Menu .lnk shortcuts (recursive).

import { execFile } from 'node:child_process';
import { readdir, readFile, stat } from 'node:fs/promises';
import { basename, join, win32 } from 'node:path';
import type { Platform } from '../actions/types.ts';

export interface InstalledApp {
  /** What the picker shows and what becomes the key's label. */
  name: string;
  /** macOS: the .app bundle path. Windows: the .lnk shortcut path. Used as the openApp target. */
  path: string;
}

export interface DirEntry {
  name: string;
  isDirectory: boolean;
}

export interface DiscoveryFs {
  /** Entries of a directory; [] when it doesn't exist or can't be read. */
  list(dir: string): Promise<DirEntry[]>;
  /** File contents; undefined when it can't be read. */
  read(path: string): Promise<Buffer | undefined>;
}

/** Converts a binary plist to JSON text (macOS: `plutil -convert json -o - <file>`). */
export type PlistToJson = (path: string) => Promise<string | undefined>;

export const nodeDiscoveryFs: DiscoveryFs = {
  async list(dir) {
    try {
      const entries = await readdir(dir, { withFileTypes: true });
      return await Promise.all(
        entries.map(async (e) => {
          // Follow symlinks: /Applications/Safari.app links into a system Cryptex.
          if (!e.isSymbolicLink()) return { name: e.name, isDirectory: e.isDirectory() };
          const target = await stat(join(dir, e.name)).catch(() => undefined);
          return { name: e.name, isDirectory: target?.isDirectory() ?? false };
        }),
      );
    } catch {
      return [];
    }
  },
  async read(path) {
    try {
      return await readFile(path);
    } catch {
      return undefined;
    }
  },
};

export const plutilToJson: PlistToJson = (path) =>
  new Promise((resolve) => {
    execFile('/usr/bin/plutil', ['-convert', 'json', '-o', '-', path], { timeout: 5_000, maxBuffer: 4 * 1024 * 1024 }, (error, stdout) =>
      resolve(error ? undefined : String(stdout)),
    );
  });

export function macAppDirs(homeDir: string): string[] {
  return ['/Applications', '/Applications/Utilities', '/System/Applications', '/System/Applications/Utilities', join(homeDir, 'Applications')];
}

// Zero-width / bidi marks some apps put in their names (WhatsApp's is "‎WhatsApp").
// eslint-disable-next-line no-control-regex
const INVISIBLE = /[\u0000-\u001f\u007f​-‏‪-‮⁠-⁤﻿]/g;

export function cleanName(raw: string): string {
  return raw.replace(INVISIBLE, '').replace(/\s+/g, ' ').trim();
}

function decodeXmlEntities(text: string): string {
  return text.replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos);/gi, (whole, ent: string) => {
    const lower = ent.toLowerCase();
    if (lower === 'amp') return '&';
    if (lower === 'lt') return '<';
    if (lower === 'gt') return '>';
    if (lower === 'quot') return '"';
    if (lower === 'apos') return "'";
    const code = lower.startsWith('#x') ? parseInt(lower.slice(2), 16) : parseInt(lower.slice(1), 10);
    return Number.isFinite(code) && code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : whole;
  });
}

/** CFBundleDisplayName, else CFBundleName, from an XML Info.plist. PURE. */
export function bundleNameFromXmlPlist(xml: string): string | undefined {
  for (const key of ['CFBundleDisplayName', 'CFBundleName']) {
    const match = new RegExp(`<key>${key}</key>\\s*<string>([^<]*)</string>`).exec(xml);
    const name = match?.[1] === undefined ? '' : cleanName(decodeXmlEntities(match[1]));
    if (name) return name;
  }
  return undefined;
}

/** Same, from `plutil -convert json` output. PURE. */
export function bundleNameFromJsonPlist(json: string): string | undefined {
  try {
    const info = JSON.parse(json) as Record<string, unknown>;
    for (const key of ['CFBundleDisplayName', 'CFBundleName']) {
      const value = info[key];
      const name = typeof value === 'string' ? cleanName(value) : '';
      if (name) return name;
    }
  } catch {
    // fall through
  }
  return undefined;
}

export interface MacDiscoveryDeps {
  fs: DiscoveryFs;
  homeDir: string;
  plistToJson: PlistToJson;
  /** Override for tests; defaults to macAppDirs(homeDir). */
  roots?: string[];
  concurrency?: number;
}

async function findBundles(fs: DiscoveryFs, roots: string[]): Promise<string[]> {
  const found: string[] = [];
  for (const root of roots) {
    for (const entry of await fs.list(root)) {
      if (!entry.isDirectory || entry.name.startsWith('.')) continue;
      const full = join(root, entry.name);
      if (entry.name.endsWith('.app')) {
        found.push(full);
        continue;
      }
      // One nested folder level, e.g. /Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app.
      for (const inner of await fs.list(full)) {
        if (inner.isDirectory && inner.name.endsWith('.app') && !inner.name.startsWith('.')) found.push(join(full, inner.name));
      }
    }
  }
  return [...new Set(found)];
}

async function macDisplayName(bundle: string, deps: MacDiscoveryDeps): Promise<string | undefined> {
  const plist = join(bundle, 'Contents', 'Info.plist');
  const bytes = await deps.fs.read(plist);
  if (!bytes) return undefined;
  const head = bytes.subarray(0, 8).toString('latin1');
  if (head.startsWith('bplist')) {
    const json = await deps.plistToJson(plist);
    return json === undefined ? undefined : bundleNameFromJsonPlist(json);
  }
  return bundleNameFromXmlPlist(bytes.toString('utf8'));
}

export async function discoverMacApps(deps: MacDiscoveryDeps): Promise<InstalledApp[]> {
  const bundles = await findBundles(deps.fs, deps.roots ?? macAppDirs(deps.homeDir));
  const named: Array<{ path: string; fileName: string; bundleName: string | undefined }> = new Array(bundles.length);
  let next = 0;
  const worker = async (): Promise<void> => {
    while (next < bundles.length) {
      const index = next++;
      const path = bundles[index] as string;
      named[index] = { path, fileName: cleanName(basename(path, '.app')), bundleName: await macDisplayName(path, deps) };
    }
  };
  await Promise.all(Array.from({ length: Math.min(Math.max(1, deps.concurrency ?? 8), bundles.length) }, worker));

  // Two different bundles claiming the same display name ("ChatGPT" and "ChatGPT Classic") would
  // be indistinguishable in the picker; those fall back to their (unique) file names.
  const counts = new Map<string, number>();
  for (const n of named) if (n.bundleName) counts.set(n.bundleName.toLowerCase(), (counts.get(n.bundleName.toLowerCase()) ?? 0) + 1);
  const apps = named.map(({ path, fileName, bundleName }) => ({
    path,
    name: bundleName && counts.get(bundleName.toLowerCase()) === 1 ? bundleName : fileName || bundleName || path,
  }));
  return sortApps(apps);
}

const WINDOWS_SKIP = /^(uninstall|remove)\b|\b(uninstall|uninstaller|help|readme|read me|documentation|release notes|license|website)$/i;

export function isUsefulShortcut(name: string): boolean {
  return !WINDOWS_SKIP.test(name.trim());
}

export interface WindowsDiscoveryDeps {
  fs: DiscoveryFs;
  /** %ProgramData% and %AppData% (either may be missing). */
  programData?: string;
  appData?: string;
  maxDepth?: number;
}

export function windowsStartMenuDirs(programData: string | undefined, appData: string | undefined): string[] {
  const tail = ['Microsoft', 'Windows', 'Start Menu', 'Programs'];
  return [programData, appData].filter((d): d is string => Boolean(d)).map((d) => win32.join(d, ...tail));
}

export async function discoverWindowsApps(deps: WindowsDiscoveryDeps): Promise<InstalledApp[]> {
  const maxDepth = deps.maxDepth ?? 6;
  const apps: InstalledApp[] = [];
  const walk = async (dir: string, depth: number): Promise<void> => {
    for (const entry of await deps.fs.list(dir)) {
      const full = win32.join(dir, entry.name);
      if (entry.isDirectory) {
        if (depth < maxDepth) await walk(full, depth + 1);
      } else if (entry.name.toLowerCase().endsWith('.lnk')) {
        const name = cleanName(entry.name.slice(0, -4));
        if (name && isUsefulShortcut(name)) apps.push({ name, path: full });
      }
    }
  };
  for (const root of windowsStartMenuDirs(deps.programData, deps.appData)) await walk(root, 0);
  // The same app often has a shortcut in both Start Menus; keep the first (all-users) one.
  const byName = new Map<string, InstalledApp>();
  for (const app of apps) if (!byName.has(app.name.toLowerCase())) byName.set(app.name.toLowerCase(), app);
  return sortApps([...byName.values()]);
}

/** Dedupe by path, then sort case-insensitively by name (path breaks ties). PURE. */
export function sortApps(apps: InstalledApp[]): InstalledApp[] {
  const unique = [...new Map(apps.map((a) => [a.path, a])).values()];
  return unique.sort((a, b) => {
    const byName = a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
    return byName !== 0 ? byName : a.path < b.path ? -1 : a.path > b.path ? 1 : 0;
  });
}

export interface AppCatalog {
  /** Cached for the session; `refresh` re-scans. */
  list(refresh?: boolean): Promise<InstalledApp[]>;
  /** Only paths from the last scan are ever accepted from the window. */
  find(path: string): InstalledApp | undefined;
}

export function createAppCatalog(discover: () => Promise<InstalledApp[]>): AppCatalog {
  let cached: Promise<InstalledApp[]> | undefined;
  let byPath = new Map<string, InstalledApp>();
  return {
    list(refresh = false) {
      if (!cached || refresh) {
        const scan = discover().then((apps) => {
          if (cached === scan) byPath = new Map(apps.map((a) => [a.path, a]));
          return apps;
        });
        scan.catch(() => {
          if (cached === scan) cached = undefined; // a failed scan is retried next time
        });
        cached = scan;
      }
      return cached;
    },
    find: (path) => byPath.get(path),
  };
}

export interface DiscoverOptions {
  platform: Platform;
  homeDir: string;
  env: NodeJS.ProcessEnv;
  fs?: DiscoveryFs;
  plistToJson?: PlistToJson;
}

export function discoverInstalledApps(options: DiscoverOptions): Promise<InstalledApp[]> {
  const fs = options.fs ?? nodeDiscoveryFs;
  if (options.platform === 'mac') return discoverMacApps({ fs, homeDir: options.homeDir, plistToJson: options.plistToJson ?? plutilToJson });
  if (options.platform === 'windows') {
    return discoverWindowsApps({ fs, ...(options.env['ProgramData'] ? { programData: options.env['ProgramData'] } : {}), ...(options.env['APPDATA'] ? { appData: options.env['APPDATA'] } : {}) });
  }
  return Promise.resolve([]);
}
