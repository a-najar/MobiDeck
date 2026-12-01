import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { formatKeys, keyNameForCode, recordShortcut } from './renderer/shortcut.ts';
import type { KeyPress } from './renderer/shortcut.ts';
import { KEY_NAMES, hotkeyUnavailableReason, splitHotkey } from '../src/actions/keys.ts';
import { formatShortcut } from '../src/action-catalog.ts';

const press = (code: string, mods: Partial<KeyPress> = {}, key = ''): KeyPress => ({ key, code, metaKey: false, ctrlKey: false, altKey: false, shiftKey: false, ...mods });

describe('shortcut recorder', () => {
  it('maps physical keys to profile.json key names (layout-independent)', () => {
    assert.equal(keyNameForCode('KeyA'), 'a');
    assert.equal(keyNameForCode('Digit4'), '4');
    assert.equal(keyNameForCode('Numpad7'), '7');
    assert.equal(keyNameForCode('F12'), 'f12');
    assert.equal(keyNameForCode('F24'), 'f24');
    assert.equal(keyNameForCode('F25'), undefined);
    assert.equal(keyNameForCode('ArrowUp'), 'up');
    assert.equal(keyNameForCode('BracketLeft'), '[');
    assert.equal(keyNameForCode('NumpadEnter'), 'enter');
    assert.equal(keyNameForCode('Semicolon'), undefined);
    assert.equal(keyNameForCode('Backquote'), undefined);
  });

  it('every name it can produce is in the companion’s key list', () => {
    const codes = [
      ...'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('').map((c) => `Key${c}`),
      ...'0123456789'.split('').flatMap((d) => [`Digit${d}`, `Numpad${d}`]),
      ...Array.from({ length: 24 }, (_, i) => `F${i + 1}`),
      'Enter', 'NumpadEnter', 'Tab', 'Space', 'Escape', 'Backspace', 'Delete', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight',
      'Home', 'End', 'PageUp', 'PageDown', 'BracketLeft', 'BracketRight', 'Slash',
    ];
    for (const code of codes) {
      const name = keyNameForCode(code);
      assert.ok(name && KEY_NAMES.has(name), `${code} → ${name}`);
    }
  });

  it('records modifiers + key in a fixed order; ⌘ is cmd on macOS', () => {
    assert.deepEqual(recordShortcut(press('Digit4', { metaKey: true, shiftKey: true }), 'mac'), { kind: 'done', keys: ['shift', 'cmd', '4'] });
    assert.deepEqual(recordShortcut(press('KeyS', { ctrlKey: true, altKey: true }), 'windows'), { kind: 'done', keys: ['ctrl', 'alt', 's'] });
    assert.deepEqual(recordShortcut(press('F5'), 'windows'), { kind: 'done', keys: ['f5'] });
    // Option+letter types a character on macOS; the physical key is what counts.
    assert.deepEqual(recordShortcut(press('KeyE', { altKey: true }, '´'), 'mac'), { kind: 'done', keys: ['alt', 'e'] });
  });

  it('recorded shortcuts pass the same check main applies', () => {
    for (const [code, mods, platform] of [
      ['KeyC', { metaKey: true }, 'mac'],
      ['ArrowLeft', { ctrlKey: true, shiftKey: true }, 'windows'],
      ['F13', {}, 'mac'],
      ['Slash', { ctrlKey: true }, 'windows'],
    ] as const) {
      const r = recordShortcut(press(code, mods), platform);
      assert.equal(r.kind, 'done');
      if (r.kind !== 'done') continue;
      const split = splitHotkey(r.keys);
      assert.equal(typeof split, 'object', String(split));
      if (typeof split !== 'string') assert.equal(hotkeyUnavailableReason(split, platform), undefined);
    }
  });

  it('modifier-only presses keep listening; unsupported keys explain why', () => {
    assert.deepEqual(recordShortcut(press('MetaLeft', { metaKey: true }, 'Meta'), 'mac'), { kind: 'pending', keys: ['cmd'] });
    assert.deepEqual(recordShortcut(press('ShiftRight', { shiftKey: true, ctrlKey: true }, 'Shift'), 'windows'), { kind: 'pending', keys: ['ctrl', 'shift'] });
    assert.equal(recordShortcut(press('Semicolon', { ctrlKey: true }, ';'), 'mac').kind, 'unsupported');
    const win = recordShortcut(press('KeyD', { metaKey: true }), 'windows');
    assert.ok(win.kind === 'unsupported' && /Windows key/.test(win.message));
    assert.equal(recordShortcut(press('F17'), 'windows').kind, 'unsupported');
    assert.equal(recordShortcut(press('F21'), 'mac').kind, 'unsupported');
  });

  it('formats like the companion does', () => {
    for (const [keys, platform] of [
      [['shift', 'cmd', '4'], 'mac'],
      [['ctrl', 'alt', 'delete'], 'windows'],
      [['ctrl', 'up'], 'mac'],
      [['f5'], 'windows'],
    ] as const) {
      assert.equal(formatKeys(keys, platform), formatShortcut(keys, platform));
    }
    assert.equal(formatKeys(['cmd', 'shift', '4'], 'mac'), '⇧⌘4');
    assert.equal(formatKeys(['ctrl', 'shift', 's'], 'windows'), 'Ctrl+Shift+S');
  });
});
