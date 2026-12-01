import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  bundleNameFromJsonPlist,
  bundleNameFromXmlPlist,
  cleanName,
  createAppCatalog,
  discoverMacApps,
  discoverWindowsApps,
  isUsefulShortcut,
  macAppDirs,
  nodeDiscoveryFs,
  sortApps,
} from './installed-apps.ts';
import type { DiscoveryFs, InstalledApp } from './installed-apps.ts';

/** A fake filesystem from a list of paths: directories end with "/", files map to contents. */
function fakeFs(tree: Record<string, string | null>, sep = '/'): DiscoveryFs & { reads: string[] } {
  const reads: string[] = [];
  const dirs = new Map<string, Map<string, boolean>>();
  const files = new Map<string, string>();
  for (const [raw, contents] of Object.entries(tree)) {
    const isDir = raw.endsWith(sep);
    const path = isDir ? raw.slice(0, -1) : raw;
    if (!isDir && contents !== null) files.set(path, contents);
    const parts = path.split(sep);
    for (let i = 1; i < parts.length; i++) {
      const parent = parts.slice(0, i).join(sep) || sep;
      const name = parts[i] as string;
      const childIsDir = i < parts.length - 1 || isDir;
      if (!dirs.has(parent)) dirs.set(parent, new Map());
      const existing = dirs.get(parent)!.get(name);
      dirs.get(parent)!.set(name, Boolean(existing) || childIsDir);
    }
  }
  return {
    reads,
    async list(dir) {
      return [...(dirs.get(dir)?.entries() ?? [])].map(([name, isDirectory]) => ({ name, isDirectory }));
    },
    async read(path) {
      reads.push(path);
      const text = files.get(path);
      return text === undefined ? undefined : Buffer.from(text, 'utf8');
    },
  };
}

const xmlPlist = (fields: Record<string, string>): string =>
  `<?xml version="1.0" encoding="UTF-8"?>\n<plist version="1.0"><dict>\n${Object.entries(fields)
    .map(([k, v]) => `\t<key>${k}</key>\n\t<string>${v}</string>`)
    .join('\n')}\n</dict></plist>`;

describe('Info.plist names', () => {
  it('prefers CFBundleDisplayName, then CFBundleName; decodes entities', () => {
    assert.equal(bundleNameFromXmlPlist(xmlPlist({ CFBundleName: 'iTerm2', CFBundleDisplayName: 'iTerm' })), 'iTerm');
    assert.equal(bundleNameFromXmlPlist(xmlPlist({ CFBundleName: 'Desk Remote Control' })), 'Desk Remote Control');
    assert.equal(bundleNameFromXmlPlist(xmlPlist({ CFBundleName: 'Tom &amp; Jerry &#x2122;' })), 'Tom & Jerry ™');
    assert.equal(bundleNameFromXmlPlist(xmlPlist({ CFBundleDisplayName: '  ', CFBundleName: 'X' })), 'X');
    assert.equal(bundleNameFromXmlPlist(xmlPlist({ CFBundleIdentifier: 'a.b' })), undefined);
  });
  it('reads plutil JSON output and strips invisible marks', () => {
    assert.equal(bundleNameFromJsonPlist(JSON.stringify({ CFBundleDisplayName: '\u200eWhatsApp', CFBundleName: 'WA' })), 'WhatsApp');
    assert.equal(bundleNameFromJsonPlist('not json'), undefined);
    assert.equal(cleanName(' a\u202e  b\n'), 'a b');
  });
});

describe('discoverMacApps', () => {
  const home = '/Users/me';
  const tree = {
    '/Applications/Safari.app/Contents/Info.plist': xmlPlist({ CFBundleName: 'Safari' }),
    '/Applications/iTerm.app/Contents/Info.plist': xmlPlist({ CFBundleName: 'iTerm2' }),
    '/Applications/WhatsApp.app/Contents/Info.plist': 'bplist00…',
    '/Applications/Plain.app/': null, // no Info.plist → file name
    '/Applications/ChatGPT.app/Contents/Info.plist': xmlPlist({ CFBundleDisplayName: 'ChatGPT' }),
    '/Applications/ChatGPT Classic.app/Contents/Info.plist': xmlPlist({ CFBundleDisplayName: 'ChatGPT' }),
    '/Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app/Contents/Info.plist': xmlPlist({ CFBundleName: 'Photoshop' }),
    '/Applications/Adobe Photoshop 2025/Deep/Too Deep.app/': null, // two folder levels: ignored
    '/Applications/Adobe Photoshop 2025/readme.txt': '',
    '/Applications/.Hidden.app/': null,
    '/Applications/notes.txt': '',
    '/Applications/Utilities/Disk Utility.app/': null,
    '/System/Applications/Calculator.app/Contents/Info.plist': xmlPlist({ CFBundleDisplayName: 'Calculator' }),
    '/System/Applications/Utilities/Terminal.app/': null,
    '/Users/me/Applications/Chrome Apps.localized/YouTube.app/': null,
    '/Users/me/Applications/zed.app/': null,
  };

  it('finds bundles one level deep plus one nested folder, names them, sorts case-insensitively', async () => {
    const fs = fakeFs(tree);
    const apps = await discoverMacApps({
      fs,
      homeDir: home,
      plistToJson: async (path) => (path === '/Applications/WhatsApp.app/Contents/Info.plist' ? JSON.stringify({ CFBundleDisplayName: '\u200eWhatsApp' }) : undefined),
    });
    assert.deepEqual(apps, [
      { name: 'Calculator', path: '/System/Applications/Calculator.app' },
      { name: 'ChatGPT', path: '/Applications/ChatGPT.app' }, // duplicate display name → file names
      { name: 'ChatGPT Classic', path: '/Applications/ChatGPT Classic.app' },
      { name: 'Disk Utility', path: '/Applications/Utilities/Disk Utility.app' },
      { name: 'iTerm2', path: '/Applications/iTerm.app' },
      { name: 'Photoshop', path: '/Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app' },
      { name: 'Plain', path: '/Applications/Plain.app' },
      { name: 'Safari', path: '/Applications/Safari.app' },
      { name: 'Terminal', path: '/System/Applications/Utilities/Terminal.app' },
      { name: 'WhatsApp', path: '/Applications/WhatsApp.app' },
      { name: 'YouTube', path: '/Users/me/Applications/Chrome Apps.localized/YouTube.app' },
      { name: 'zed', path: '/Users/me/Applications/zed.app' },
    ]);
  });

  it('dedupes by path when roots overlap and tolerates missing roots', async () => {
    const apps = await discoverMacApps({
      fs: fakeFs({ '/Applications/A.app/': null }),
      homeDir: home,
      plistToJson: async () => undefined,
      roots: ['/Applications', '/Applications', '/Nope'],
    });
    assert.deepEqual(apps, [{ name: 'A', path: '/Applications/A.app' }]);
  });

  it('scans the standard folders', () => {
    assert.deepEqual(macAppDirs(home), ['/Applications', '/Applications/Utilities', '/System/Applications', '/System/Applications/Utilities', '/Users/me/Applications']);
  });
});

describe('discoverWindowsApps (fake fs; untested on real Windows here)', () => {
  const pd = 'C:\\ProgramData\\Microsoft\\Windows\\Start Menu\\Programs';
  const ad = 'C:\\Users\\me\\AppData\\Roaming\\Microsoft\\Windows\\Start Menu\\Programs';
  const tree = {
    [`${pd}\\Google Chrome.lnk`]: '',
    [`${pd}\\7-Zip\\7-Zip File Manager.lnk`]: '',
    [`${pd}\\7-Zip\\7-Zip Help.lnk`]: '',
    [`${pd}\\Foo\\Uninstall Foo.lnk`]: '',
    [`${pd}\\Foo\\Foo.lnk`]: '',
    [`${pd}\\Foo\\Readme.lnk`]: '',
    [`${pd}\\Foo\\Website.url`]: '',
    [`${ad}\\Spotify.lnk`]: '',
    [`${ad}\\google chrome.lnk`]: '', // same app in the per-user menu: dropped
  };

  it('walks both Start Menus recursively, keeps .lnk files, skips uninstallers/help/readme', async () => {
    const apps = await discoverWindowsApps({ fs: fakeFs(tree, '\\'), programData: 'C:\\ProgramData', appData: 'C:\\Users\\me\\AppData\\Roaming' });
    assert.deepEqual(apps, [
      { name: '7-Zip File Manager', path: `${pd}\\7-Zip\\7-Zip File Manager.lnk` },
      { name: 'Foo', path: `${pd}\\Foo\\Foo.lnk` },
      { name: 'Google Chrome', path: `${pd}\\Google Chrome.lnk` },
      { name: 'Spotify', path: `${ad}\\Spotify.lnk` },
    ]);
  });

  it('recognises non-app shortcuts', () => {
    for (const name of ['Uninstall Foo', 'Foo Uninstaller', 'Foo Help', 'Read Me', 'README', 'Release Notes', 'Website']) assert.equal(isUsefulShortcut(name), false, name);
    for (const name of ['Help Scout', 'Notepad++', 'Foo Helper App']) assert.equal(isUsefulShortcut(name), true, name);
  });
});

describe('sortApps and the catalog', () => {
  it('sorts case-insensitively, deduping by path', () => {
    const apps = sortApps([
      { name: 'beta', path: '/b' },
      { name: 'Alpha', path: '/a' },
      { name: 'alpha', path: '/a2' },
      { name: 'Beta again', path: '/b' },
    ]);
    assert.deepEqual(apps.map((a) => a.path), ['/a', '/a2', '/b']);
  });

  it('caches the scan for the session, re-scans on refresh, and only knows scanned paths', async () => {
    let scans = 0;
    let result: InstalledApp[] = [{ name: 'A', path: '/A.app' }];
    const catalog = createAppCatalog(async () => {
      scans++;
      return result;
    });
    assert.equal(catalog.find('/A.app'), undefined); // nothing scanned yet
    await catalog.list();
    await catalog.list();
    assert.equal(scans, 1);
    assert.deepEqual(catalog.find('/A.app'), { name: 'A', path: '/A.app' });
    result = [{ name: 'B', path: '/B.app' }];
    await catalog.list(true);
    assert.equal(scans, 2);
    assert.equal(catalog.find('/A.app'), undefined);
    assert.ok(catalog.find('/B.app'));
  });

  it('retries after a failed scan', async () => {
    let fail = true;
    const catalog = createAppCatalog(async () => {
      if (fail) throw new Error('boom');
      return [];
    });
    await assert.rejects(catalog.list(), /boom/);
    fail = false;
    assert.deepEqual(await catalog.list(), []);
  });
});

describe('nodeDiscoveryFs (real filesystem)', () => {
  it('treats a symlink to a bundle directory as a directory (e.g. /Applications/Safari.app)', async () => {
    const { mkdtempSync, mkdirSync, symlinkSync, rmSync, writeFileSync } = await import('node:fs');
    const { tmpdir } = await import('node:os');
    const { join } = await import('node:path');
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-apps-'));
    try {
      mkdirSync(join(dir, 'real', 'Linked.app', 'Contents'), { recursive: true });
      writeFileSync(join(dir, 'real', 'Linked.app', 'Contents', 'Info.plist'), xmlPlist({ CFBundleName: 'Linked' }));
      mkdirSync(join(dir, 'Applications'));
      symlinkSync(join(dir, 'real', 'Linked.app'), join(dir, 'Applications', 'Linked.app'));
      symlinkSync(join(dir, 'nowhere'), join(dir, 'Applications', 'Broken.app'));
      const apps = await discoverMacApps({ fs: nodeDiscoveryFs, homeDir: dir, plistToJson: async () => undefined, roots: [join(dir, 'Applications')] });
      assert.deepEqual(apps, [{ name: 'Linked', path: join(dir, 'Applications', 'Linked.app') }]);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});
