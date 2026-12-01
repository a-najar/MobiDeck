import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { APP_DEFAULTS, FALLBACK_ITEMS, appKeyMatches, builtInDefaultFor, exeName } from './app-defaults.ts';
import { STRIP_LIMITS, validateStripConfig } from './config.ts';
import type { StripItemConfig } from './config.ts';
import { buildCommands } from '../actions/build-commands.ts';
import type { Action } from '../actions/types.ts';
import type { ValidationError } from '../actions/validate.ts';
import { isIconName } from '../icons.ts';

/** Turns table items back into profile.json syntax, to run them through the user validator. */
function asConfig(items: readonly StripItemConfig[]): unknown[] {
  return items.map((item) => (item.kind === 'builtin' ? item.id : item));
}

const group = (app: Parameters<typeof builtInDefaultFor>[0]): string | undefined => builtInDefaultFor(app)?.group;

describe('built-in per-app strip defaults', () => {
  it('every entry is a valid strip item list, calm (icons, no emoji glyphs, no colours)', () => {
    for (const entry of [...APP_DEFAULTS, { group: 'fallback', match: {}, items: [...FALLBACK_ITEMS] }]) {
      const errors: ValidationError[] = [];
      const config = validateStripConfig({ items: asConfig(entry.items) }, entry.group, errors);
      assert.deepEqual(errors, [], entry.group);
      assert.ok(config);
      assert.ok(entry.items.length > 0 && entry.items.length <= STRIP_LIMITS.maxItems, entry.group);
      for (const item of entry.items) {
        if (item.kind === 'builtin') continue;
        assert.ok(item.icon && isIconName(item.icon), `${entry.group}/${item.id} has an icon`);
        assert.equal(item.glyph, undefined, `${entry.group}/${item.id} has no glyph`);
        if (item.kind === 'button') assert.equal(item.background, undefined, `${entry.group}/${item.id} has no colour`);
      }
    }
  });

  it('every action can actually be built on the platforms it names', () => {
    for (const entry of APP_DEFAULTS) {
      for (const item of entry.items) {
        if (item.kind !== 'button') continue;
        const action = item.action as Exclude<Action, { type: string }> | Action;
        const sides = action.type === undefined ? (['mac', 'windows'] as const).filter((p) => (action as { mac?: Action; windows?: Action })[p]) : (['mac', 'windows'] as const);
        assert.ok(sides.length > 0, `${entry.group}/${item.id}`);
        for (const platform of sides) {
          const built = buildCommands(item.action, platform);
          assert.ok(built.ok, `${entry.group}/${item.id} on ${platform}: ${built.ok ? '' : built.message}`);
        }
      }
    }
  });

  it('matches browsers by name, bundle id and Windows exe', () => {
    assert.equal(group({ name: 'Safari' }), 'browser');
    assert.equal(group({ name: 'Something', bundleId: 'com.google.Chrome' }), 'browser');
    assert.equal(group({ name: 'Google Chrome', exe: 'chrome', path: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe' }), 'browser');
    assert.equal(group({ name: 'Arc', bundleId: 'company.thebrowser.Browser' }), 'browser');
    assert.equal(group({ name: 'Microsoft Edge', path: 'C:\\x\\msedge.exe' }), 'browser');
    const ids = builtInDefaultFor({ name: 'Firefox' })?.items.map((i) => i.id);
    assert.deepEqual(ids, ['back', 'forward', 'reload', 'address', 'new-tab', 'tab-left', 'tab-right']);
  });

  it('matches Finder, terminals, IDEs (incl. every JetBrains bundle), chat, music and notes', () => {
    assert.equal(group({ name: 'Finder', bundleId: 'com.apple.finder' }), 'finder');
    assert.equal(group({ name: 'File Explorer', exe: 'explorer' }), 'explorer');
    assert.equal(group({ name: 'Terminal', bundleId: 'com.apple.Terminal' }), 'terminal');
    assert.equal(group({ name: 'iTerm2', bundleId: 'com.googlecode.iterm2' }), 'iterm');
    assert.equal(group({ name: 'Code', bundleId: 'com.microsoft.VSCode' }), 'vscode');
    assert.equal(group({ name: 'Android Studio', bundleId: 'com.google.android.studio' }), 'jetbrains');
    assert.equal(group({ name: 'WebStorm', bundleId: 'com.jetbrains.WebStorm' }), 'jetbrains');
    assert.equal(group({ name: 'Something New', bundleId: 'com.jetbrains.something' }), 'jetbrains');
    assert.equal(group({ name: 'Studio', exe: 'studio64' }), 'jetbrains');
    assert.equal(group({ name: 'Messages', bundleId: 'com.apple.MobileSMS' }), 'messaging');
    assert.equal(group({ name: 'Slack' }), 'messaging');
    assert.equal(group({ name: 'Music', bundleId: 'com.apple.Music' }), 'music');
    assert.equal(group({ name: 'Spotify', exe: 'Spotify' }), 'spotify');
    assert.equal(group({ name: 'Notes', bundleId: 'com.apple.Notes' }), 'notes');
    assert.equal(group({ name: 'TextEdit' }), 'textedit');
    assert.equal(group({ name: 'Calculator', bundleId: 'com.apple.calculator' }), undefined);
  });

  it('Spotify media buttons target Spotify on macOS', () => {
    const play = builtInDefaultFor({ name: 'Spotify' })?.items.find((i) => i.id === 'track-play');
    assert.deepEqual(play?.kind === 'button' && play.action, { mac: { type: 'media', command: 'playPause', app: 'Spotify' }, windows: { type: 'media', command: 'playPause' } });
  });

  it('the fallback (unknown apps) is media buttons, not the emoji scrubber', () => {
    assert.deepEqual(FALLBACK_ITEMS.map((i) => i.id), ['track-previous', 'track-play', 'track-next']);
  });
});

describe('profile apps keys', () => {
  it('match by name, bundle id or exe (with or without .exe), case-insensitively', () => {
    const safari = { name: 'Safari', bundleId: 'com.apple.Safari', path: '/Applications/Safari.app' };
    assert.ok(appKeyMatches(safari, 'safari'));
    assert.ok(appKeyMatches(safari, 'com.apple.safari'));
    assert.ok(!appKeyMatches(safari, 'Safar'));
    const chrome = { name: 'Google Chrome', path: 'C:\\Program Files\\Google\\Chrome\\chrome.exe' };
    assert.ok(appKeyMatches(chrome, 'chrome'));
    assert.ok(appKeyMatches(chrome, 'Chrome.exe'));
    assert.equal(exeName('/Applications/Safari.app'), undefined);
  });
});
