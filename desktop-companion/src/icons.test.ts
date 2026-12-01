import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { ICON_NAMES, deriveIcon, isIconName } from './icons.ts';
import type { Action } from './actions/types.ts';

describe('icon names (v1.3)', () => {
  it('is exactly the PROTOCOL.md v1.3 table, kebab-case and unique', () => {
    const spec = readFileSync(new URL('../../protocol/PROTOCOL.md', import.meta.url), 'utf8');
    // Only the v1.3 table (v1.4 appended rows to it); later sections have tables of their own.
    const section = spec.slice(spec.indexOf('# v1.3'), spec.indexOf('# v1.4'));
    const table = section.split('\n').filter((line) => /^\| [a-z /]+ \| `/.test(line));
    const names = table.flatMap((line) => [...line.split('|')[2]!.matchAll(/`([a-z-]+)`/g)].map((m) => m[1]));
    assert.equal(names.length, 95);
    assert.deepEqual([...ICON_NAMES], names);
    assert.equal(new Set(ICON_NAMES).size, ICON_NAMES.length);
    for (const name of ICON_NAMES) assert.match(name, /^[a-z]+(-[a-z]+)*$/);
    assert.ok(isIconName('play-pause'));
    assert.ok(!isIconName('Play-Pause'));
    assert.ok(!isIconName('rocket'));
    assert.ok(!isIconName(3));
  });
});

describe('deriveIcon', () => {
  const cases: Array<[string, Action, string | undefined]> = [
    ['media playPause', { type: 'media', command: 'playPause' }, 'play-pause'],
    ['media next', { type: 'media', command: 'next' }, 'next'],
    ['media previous', { type: 'media', command: 'previous' }, 'previous'],
    ['media volumeUp', { type: 'media', command: 'volumeUp' }, 'volume-up'],
    ['media volumeDown', { type: 'media', command: 'volumeDown' }, 'volume-down'],
    ['media mute', { type: 'media', command: 'mute' }, 'mute'],
    ['openUrl', { type: 'openUrl', url: 'https://x.dev/' }, 'globe'],
    ['text', { type: 'text', text: 'hi' }, 'text'],
    ['shell', { type: 'shell', command: 'say hi' }, 'terminal'],
    ['openApp (gets the app icon instead)', { type: 'openApp', app: 'Notes' }, undefined],
    ['mac screenshot', { type: 'hotkey', keys: ['cmd', 'shift', '4'] }, 'screenshot'],
    ['mac screenshot 5', { type: 'hotkey', keys: ['shift', 'cmd', '5'] }, 'screenshot'],
    ['windows snipping', { type: 'hotkey', keys: ['ctrl', 'alt', 's'] }, 'screenshot'],
    ['copy', { type: 'hotkey', keys: ['cmd', 'c'] }, 'copy'],
    ['paste (ctrl)', { type: 'hotkey', keys: ['ctrl', 'v'] }, 'paste'],
    ['undo', { type: 'hotkey', keys: ['cmd', 'z'] }, 'undo'],
    ['redo', { type: 'hotkey', keys: ['cmd', 'shift', 'z'] }, 'redo'],
    ['escape', { type: 'hotkey', keys: ['escape'] }, 'escape'],
    ['other hotkey', { type: 'hotkey', keys: ['cmd', 'alt', 'k'] }, 'keyboard'],
    ['multi of mixed steps', { type: 'multi', delayMs: 0, actions: [{ type: 'hotkey', keys: ['cmd', 'c'] }, { type: 'hotkey', keys: ['cmd', 'v'] }] }, 'command'],
    ['multi of one kind', { type: 'multi', delayMs: 0, actions: [{ type: 'text', text: 'a' }, { type: 'text', text: 'b' }] }, 'text'],
  ];
  for (const [name, action, icon] of cases) {
    it(name, () => assert.equal(deriveIcon(action, 'mac'), icon));
  }

  it('picks the platform variant (and the first one without a platform)', () => {
    const action: Action = { mac: { type: 'hotkey', keys: ['cmd', 'shift', '4'] }, windows: { type: 'text', text: 'x' } };
    assert.equal(deriveIcon(action, 'mac'), 'screenshot');
    assert.equal(deriveIcon(action, 'windows'), 'text');
    assert.equal(deriveIcon(action), 'screenshot');
    assert.equal(deriveIcon({ windows: { type: 'text', text: 'x' } }, 'mac'), undefined);
  });

  it('every derived icon is a valid name', () => {
    for (const [, action] of cases) {
      const icon = deriveIcon(action, 'mac');
      if (icon !== undefined) assert.ok(isIconName(icon), icon);
    }
  });
});
