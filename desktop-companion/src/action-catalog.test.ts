import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { MAC_KEEP_AWAKE, MAC_KEEP_AWAKE_ARGS, MAC_SLEEP_DISPLAY, MAC_WAKE_DISPLAY, CATALOG_ENTRY_IDS, actionCatalogView, buildCatalogKey, catalogEntryPlatforms, formatShortcut, parseActionParams, shellQuote } from './action-catalog.ts';
import type { ActionParams, BuildContext, PickedPath } from './action-catalog.ts';
import { buildCommands } from './actions/build-commands.ts';
import { validateProfileConfig } from './config.ts';
import { isIconName } from './icons.ts';
import type { PlatformKey } from './profile-editor.ts';

const PLATFORMS: PlatformKey[] = ['mac', 'windows'];

function ctx(platform: PlatformKey, picked: PickedPath[] = []): BuildContext {
  return { platform, findPickedPath: (p) => picked.find((x) => x.path === p) };
}

/** Sample parameters that make each form valid on the given platform. */
function sampleParams(entryId: string, platform: PlatformKey): { params: ActionParams; picked: PickedPath[] } {
  switch (entryId) {
    case 'shortcut':
      return { params: { keys: platform === 'mac' ? ['cmd', 'shift', 'k'] : ['ctrl', 'shift', 'k'] }, picked: [] };
    case 'type-text':
      return { params: { text: 'Hello\nworld' }, picked: [] };
    case 'open-website':
      return { params: { url: 'https://example.com/a b' }, picked: [] };
    case 'open-path': {
      const path = platform === 'mac' ? "/Users/me/Docs/it's here.pdf" : 'C:\\Users\\me\\Docs\\report.pdf';
      return { params: { path }, picked: [{ path, isDirectory: false }] };
    }
    case 'shell-command':
      return { params: { command: 'echo hi' }, picked: [] };
    case 'snippet':
      return { params: { snippet: 'sig' }, picked: [] };
    default:
      return { params: {}, picked: [] };
  }
}

/** Wraps a built key in a one-key profile and runs the normal config validator on it. */
function validates(key: Record<string, unknown>): void {
  const profile = { name: 'T', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [{ id: 'k', slot: 0, ...key }] }], snippets: [{ id: 'sig', name: 'Sig', text: 'hi' }] };
  const result = validateProfileConfig(profile);
  assert.equal(result.ok, true, JSON.stringify(result));
}

describe('action catalogue', () => {
  it('every entry builds a valid, runnable action on each platform it lists, and is refused elsewhere', () => {
    assert.ok(CATALOG_ENTRY_IDS.length >= 17);
    for (const id of CATALOG_ENTRY_IDS) {
      const platforms = catalogEntryPlatforms(id)!;
      assert.ok(platforms.length > 0, id);
      for (const platform of PLATFORMS) {
        const { params, picked } = sampleParams(id, platform);
        const built = buildCatalogKey(id, params, ctx(platform, picked));
        if (!platforms.includes(platform)) {
          assert.equal(built.ok, false, `${id} on ${platform} should be platform-limited`);
          if (!built.ok) assert.match(built.message, /not available on/);
          continue;
        }
        if (!built.ok) assert.fail(`${id} on ${platform}: ${built.message}`);
        const { key } = built;
        assert.match(key.idBase, /^[a-z]+-[a-z0-9-]+$/, id);
        assert.ok(key.label.length > 0, id);
        if (key.icon !== undefined) assert.ok(isIconName(key.icon), `${id}: ${key.icon}`);
        assert.equal('glyph' in key, false);
        validates({
          label: key.label,
          ...(key.action ? { action: key.action } : {}),
          ...(key.toggle ? { toggle: key.toggle } : {}),
          ...(key.live ? { live: key.live } : {}),
          ...(key.icon ? { icon: key.icon } : {}),
          ...(key.image === null ? { image: null } : {}),
        });
        // v1.4: toggle and live keys are defined by `toggle` / `live`; everything else runs an action.
        assert.ok(key.action || key.toggle || key.live, `${id}: a catalogue key always does something`);
        if (!key.action) continue;
        // v1.6: sendClipboard / sendFiles run in the relay service, never as processes.
        if ('type' in key.action && (key.action.type === 'sendClipboard' || key.action.type === 'sendFiles')) continue;
        // snippet / pasteClip become a `text` action at press time (actions/prepare.ts).
        const pressTime = 'type' in key.action && (key.action.type === 'snippet' || key.action.type === 'pasteClip');
        const commands = buildCommands(pressTime ? { type: 'text', text: 'prepared' } : key.action, platform);
        assert.equal(commands.ok, true, `${id} on ${platform}: ${JSON.stringify(commands)}`);
      }
    }
  });

  it('platform-limited entries are exactly the ones Windows cannot send', () => {
    const macOnly = CATALOG_ENTRY_IDS.filter((id) => catalogEntryPlatforms(id)!.join() === 'mac');
    assert.deepEqual(macOnly.sort(), ['emoji', 'keep-awake', 'live-now-playing', 'screenshot-full', 'sleep-display', 'toggle-focus', 'toggle-mic', 'wake-display']);
  });

  it('system entries write both platform variants (portable profile), like the example profile', () => {
    const built = buildCatalogKey('screenshot-area', {}, ctx('mac'));
    assert.ok(built.ok);
    if (!built.ok) return;
    assert.deepEqual(built.key.action, {
      mac: { type: 'hotkey', keys: ['cmd', 'shift', '4'] },
      windows: { type: 'openApp', app: 'ms-screenclip:' },
    });
    assert.equal(built.key.icon, 'screenshot');
    assert.equal(built.key.image, null, 'no app picture for a Windows shell URI');
    assert.equal(built.key.idBase, 'system-screenshot');
    const lock = buildCatalogKey('lock-screen', {}, ctx('windows'));
    assert.ok(lock.ok && lock.key.action?.type === undefined && lock.key.action?.windows?.type === 'shell');
    const commands = buildCommands(lock.ok && lock.key.action ? lock.key.action : { type: 'text', text: 'x' }, 'windows');
    assert.ok(commands.ok && commands.commands[0]?.args.at(-1) === "rundll32.exe 'user32.dll,LockWorkStation'");
  });

  it('display entries are mac-only shell actions with fixed commands', () => {
    const expected = { 'sleep-display': MAC_SLEEP_DISPLAY, 'wake-display': MAC_WAKE_DISPLAY } as const;
    for (const [id, command] of Object.entries(expected)) {
      const built = buildCatalogKey(id, {}, ctx('mac'));
      assert.ok(built.ok, id);
      if (!built.ok) continue;
      assert.deepEqual(built.key.action, { mac: { type: 'shell', command } });
      assert.equal(catalogEntryPlatforms(id)?.includes('windows'), false);
      assert.equal(buildCatalogKey(id, {}, ctx('windows')).ok, false, `${id} is not offered on Windows`);
    }
    assert.doesNotMatch(MAC_WAKE_DISPLAY, /password|keystroke/i, 'wake never types anything');
  });

  it('keep awake toggles: first run starts the marked process, second run stops it', () => {
    // Same script with a harmless stand-in for caffeinate: a sleep whose duration is unique to
    // this test run, so the exact-match pkill can only ever see our own process.
    const marker = `600.${process.pid}`;
    const script = MAC_KEEP_AWAKE.replaceAll('/usr/bin/caffeinate', '/bin/sleep').replaceAll(MAC_KEEP_AWAKE_ARGS, marker);
    const running = (): boolean => {
      try {
        execFileSync('/usr/bin/pgrep', ['-f', '-x', `/bin/sleep ${marker}`]);
        return true;
      } catch {
        return false;
      }
    };
    try {
      assert.equal(running(), false);
      execFileSync('/bin/sh', ['-c', script]);
      execFileSync('/bin/sleep', ['0.3']);
      assert.equal(running(), true, 'first press starts it');
      execFileSync('/bin/sh', ['-c', script]);
      execFileSync('/bin/sleep', ['0.3']);
      assert.equal(running(), false, 'second press stops it');
    } finally {
      try { execFileSync('/usr/bin/pkill', ['-f', '-x', `/bin/sleep ${marker}`]); } catch { /* already gone */ }
    }
  });

  it('media entries: default player omitted, Spotify kept, anything else refused', () => {
    const a = buildCatalogKey('play-pause', {}, ctx('mac'));
    assert.ok(a.ok);
    if (a.ok) assert.deepEqual(a.key, { idBase: 'media-play-pause', label: 'Play/Pause', icon: 'play-pause', action: { type: 'media', command: 'playPause' } });
    const b = buildCatalogKey('next-track', { player: 'Spotify', label: '  Skip  ' }, ctx('mac'));
    assert.ok(b.ok);
    if (b.ok) assert.deepEqual(b.key, { idBase: 'media-skip', label: 'Skip', icon: 'next', action: { type: 'media', command: 'next', app: 'Spotify' } });
    const c = buildCatalogKey('next-track', { player: 'Terminal' }, ctx('mac'));
    assert.equal(c.ok, false);
  });

  it('shortcut: validated key names, per-platform, icon derived, id from the keys', () => {
    const copy = buildCatalogKey('shortcut', { keys: ['cmd', 'c'] }, ctx('mac'));
    assert.ok(copy.ok);
    if (copy.ok) {
      assert.deepEqual(copy.key.action, { mac: { type: 'hotkey', keys: ['cmd', 'c'] } });
      assert.equal(copy.key.icon, 'copy');
      assert.equal(copy.key.label, '⌘C');
      assert.equal(copy.key.idBase, 'hotkey-cmd-c');
    }
    const shot = buildCatalogKey('shortcut', { keys: ['shift', 'cmd', '4'] }, ctx('mac'));
    assert.ok(shot.ok && shot.key.icon === 'screenshot' && shot.key.label === '⇧⌘4');
    const plain = buildCatalogKey('shortcut', { keys: ['f5'] }, ctx('windows'));
    assert.ok(plain.ok && plain.key.label === 'F5' && plain.key.icon === 'keyboard');
    for (const keys of [[], ['cmd'], ['ctrl', 'nope'], ['ctrl', 'a', 'b'], ['ctrl', 'ctrl', 'a']]) {
      assert.equal(buildCatalogKey('shortcut', { keys }, ctx('mac')).ok, false, keys.join('+'));
    }
    const win = buildCatalogKey('shortcut', { keys: ['win', 'd'] }, ctx('windows'));
    assert.ok(!win.ok && /Windows\/Command key/.test(win.message));
    assert.equal(buildCatalogKey('shortcut', { keys: ['f20'] }, ctx('windows')).ok, false);
    assert.equal(buildCatalogKey('shortcut', { keys: ['f22'] }, ctx('mac')).ok, false);
  });

  it('website: http(s) only, scheme added for bare hosts, label from the host', () => {
    const ok = buildCatalogKey('open-website', { url: 'www.github.com/anthropics' }, ctx('mac'));
    assert.ok(ok.ok);
    if (ok.ok) assert.deepEqual(ok.key, { idBase: 'url-github-com', label: 'github.com', icon: 'globe', action: { type: 'openUrl', url: 'https://www.github.com/anthropics' } });
    for (const url of ['', 'javascript:alert(1)', 'file:///etc/passwd', 'ftp://x.example', 'http://', `https://x.example/${'a'.repeat(2100)}`]) {
      assert.equal(buildCatalogKey('open-website', { url }, ctx('mac')).ok, false, url.slice(0, 30));
    }
  });

  it('text: multi-line kept (CRLF normalised), length and control characters checked', () => {
    const ok = buildCatalogKey('type-text', { text: 'Thanks!\r\nSee you' }, ctx('windows'));
    assert.ok(ok.ok);
    if (ok.ok) assert.deepEqual(ok.key, { idBase: 'text-thanks', label: 'Thanks!', icon: 'text', action: { type: 'text', text: 'Thanks!\nSee you' } });
    assert.equal(buildCatalogKey('type-text', { text: '   ' }, ctx('mac')).ok, false);
    assert.equal(buildCatalogKey('type-text', { text: 'x'.repeat(2001) }, ctx('mac')).ok, false);
    assert.equal(buildCatalogKey('type-text', { text: 'a\u0007b' }, ctx('mac')).ok, false);
  });

  it('open file/folder: only dialog paths; quoted for /usr/bin/open on macOS, Start-Process on Windows', () => {
    const evil = "/Users/me/x'; rm -rf ~; echo '.txt";
    const mac = buildCatalogKey('open-path', { path: evil }, ctx('mac', [{ path: evil, isDirectory: false }]));
    assert.ok(mac.ok);
    if (mac.ok) {
      assert.deepEqual(mac.key.action, { mac: { type: 'shell', command: `/usr/bin/open -- '/Users/me/x'\\''; rm -rf ~; echo '\\''.txt'` } });
      assert.equal(mac.key.icon, 'file');
    }
    const folder = buildCatalogKey('open-path', { path: '/Users/me/Projects' }, ctx('mac', [{ path: '/Users/me/Projects', isDirectory: true }]));
    assert.ok(folder.ok && folder.key.icon === 'folder' && folder.key.label === 'Projects' && folder.key.idBase === 'open-projects');
    const app = buildCatalogKey('open-path', { path: '/Applications/Foo Bar.app' }, ctx('mac', [{ path: '/Applications/Foo Bar.app', isDirectory: true }]));
    assert.ok(app.ok && app.key.icon === undefined && app.key.label === 'Foo Bar');
    if (app.ok) assert.deepEqual(app.key.action, { mac: { type: 'openApp', app: '/Applications/Foo Bar.app' } });
    const win = buildCatalogKey('open-path', { path: 'C:\\Users\\me\\Music' }, ctx('windows', [{ path: 'C:\\Users\\me\\Music', isDirectory: true }]));
    assert.ok(win.ok);
    if (win.ok) {
      assert.deepEqual(win.key.action, { windows: { type: 'openApp', app: 'C:\\Users\\me\\Music' } });
      assert.equal(win.key.image, null);
      assert.equal(win.key.label, 'Music');
    }
    const notPicked = buildCatalogKey('open-path', { path: '/etc/passwd' }, ctx('mac'));
    assert.ok(!notPicked.ok && /Choose… dialog/.test(notPicked.message));
    assert.equal(buildCatalogKey('open-path', {}, ctx('mac')).ok, false);
  });

  it('shellQuote survives a round trip through sh (printf only)', { skip: process.platform === 'win32' }, () => {
    assert.equal(shellQuote("a'b"), `'a'\\''b'`);
    for (const value of ["it's", '$(echo pwned) `id` "z" \\ ; | & > <', "''", ' spaced  out ', 'ünïcødé 🎛']) {
      assert.equal(execFileSync('/bin/sh', ['-c', `printf %s ${shellQuote(value)}`], { encoding: 'utf8' }), value);
    }
  });

  it('shell: this platform only, terminal icon, label from the program name', () => {
    const r = buildCatalogKey('shell-command', { command: '/usr/local/bin/obs-cli scene switch' }, ctx('mac'));
    assert.ok(r.ok);
    if (r.ok) assert.deepEqual(r.key, { idBase: 'shell-obs-cli', label: 'obs-cli', icon: 'terminal', action: { mac: { type: 'shell', command: '/usr/local/bin/obs-cli scene switch' } } });
    assert.equal(buildCatalogKey('shell-command', { command: '  ' }, ctx('mac')).ok, false);
  });

  it('refuses unknown entry ids', () => {
    const r = buildCatalogKey('rm-rf', {}, ctx('mac'));
    assert.ok(!r.ok && /not in the list/.test(r.message));
    assert.equal(buildCatalogKey('constructor', {}, ctx('mac')).ok, false);
  });

  it('formatShortcut', () => {
    assert.equal(formatShortcut(['cmd', 'shift', '4'], 'mac'), '⇧⌘4');
    assert.equal(formatShortcut(['ctrl', 'alt', 'delete'], 'windows'), 'Ctrl+Alt+Delete');
    assert.equal(formatShortcut(['ctrl', 'up'], 'mac'), '⌃↑');
  });

  it('the window view has names, icons and availability but no actions', () => {
    const mac = actionCatalogView('mac', 24);
    const all = mac.categories.flatMap((c) => c.entries);
    assert.deepEqual(all.map((e) => e.id).sort(), [...CATALOG_ENTRY_IDS].sort());
    assert.deepEqual(mac.categories.map((c) => c.name), ['Media', 'Sound', 'System', 'Custom', 'Advanced', 'Live & toggles', 'Meetings', 'Clipboard & snippets', 'Other computers']);
    assert.ok(all.every((e) => isIconName(e.icon) && e.available));
    assert.ok(!JSON.stringify(mac).includes('"type"'), 'no actions in the view');
    const win = actionCatalogView('windows', 24).categories.flatMap((c) => c.entries);
    assert.equal(win.find((e) => e.id === 'emoji')?.available, false);
    assert.equal(win.find((e) => e.id === 'mission-control')?.name, 'Task view');
    assert.ok(actionCatalogView('unsupported', 24).categories.flatMap((c) => c.entries).every((e) => !e.available));
  });
});

describe('parseActionParams (IPC input)', () => {
  it('accepts known string fields and key lists', () => {
    assert.deepEqual(parseActionParams(undefined), {});
    assert.deepEqual(parseActionParams({ label: 'Hi', keys: ['CMD', 'C'], text: 'a\nb\tc' }), { label: 'Hi', keys: ['cmd', 'c'], text: 'a\nb\tc' });
  });

  it('rejects raw actions, unknown fields, wrong types, control characters and oversize values', () => {
    for (const bad of [
      null,
      [],
      'x',
      { action: { type: 'shell', command: 'rm -rf ~' } },
      { type: 'shell' },
      { label: 5 },
      { label: 'a\nb' },
      { url: 'https://x.example/\u0000' },
      { keys: 'cmd+c' },
      { keys: [] },
      { keys: ['a', 'b', 'c', 'd', 'e', 'f', 'g'] },
      { keys: [1] },
      { text: 'x'.repeat(2001) },
      { path: 'p'.repeat(1025) },
      { player: 'x'.repeat(33) },
      { __proto__: { x: 1 }, constructor: 'x' },
    ]) {
      assert.equal(parseActionParams(bad), undefined, JSON.stringify(bad));
    }
  });
});
