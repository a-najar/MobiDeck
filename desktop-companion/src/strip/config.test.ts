import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DEFAULT_CONTROLS, validateStripConfig } from './config.ts';
import type { StripConfig } from './config.ts';
import type { ValidationError } from '../actions/validate.ts';
import { validateProfileConfig } from '../config.ts';

function validate(input: unknown): { config?: StripConfig; errors: ValidationError[] } {
  const errors: ValidationError[] = [];
  const config = validateStripConfig(input, 'touchStrip', errors);
  return config ? { config, errors } : { errors };
}

const back = { id: 'back', label: 'Back', icon: 'back', action: { type: 'hotkey', keys: ['cmd', '['] } };

describe('touchStrip config', () => {
  it('fills defaults for an empty block', () => {
    const { config, errors } = validate({});
    assert.deepEqual(errors, []);
    assert.deepEqual(config, { enabled: true, escape: true, functionKeys: true, builtInApps: true, controls: [...DEFAULT_CONTROLS], apps: [] });
  });

  it('accepts flags, controls in order, items, built-in names and per-app lists', () => {
    const { config, errors } = validate({
      enabled: false,
      escape: false,
      functionKeys: false,
      builtInApps: false,
      controls: ['volume', 'next'],
      items: [back, 'emoji', { id: 'faces', kind: 'scrubber', label: 'Faces', icon: 'emoji', items: [{ glyph: '🙂', action: { type: 'text', text: '🙂' } }] }],
      apps: { Safari: [back], 'com.apple.Notes': ['emoji'] },
      futureField: 1,
    });
    assert.deepEqual(errors, []);
    assert.equal(config?.enabled, false);
    assert.deepEqual(config?.controls, ['volume', 'next']);
    assert.deepEqual(config?.items?.map((i) => [i.kind, i.id]), [['button', 'back'], ['builtin', 'emoji'], ['scrubber', 'faces']]);
    assert.deepEqual(config?.apps.map((a) => a.match), ['Safari', 'com.apple.Notes']);
  });

  it('defaults an item kind to button and keeps its action', () => {
    const { config } = validate({ items: [{ id: 'x', label: 'X', action: { type: 'text', text: 'x' } }] });
    const item = config?.items?.[0];
    assert.equal(item?.kind, 'button');
    assert.deepEqual(item?.kind === 'button' && item.action, { type: 'text', text: 'x' });
  });

  const bad: Array<[string, unknown, string]> = [
    ['non-object', 'yes', 'touchStrip'],
    ['flag type', { escape: 'no' }, 'touchStrip.escape'],
    ['unknown control', { controls: ['siri'] }, 'touchStrip.controls[0]'],
    ['duplicate control', { controls: ['volume', 'volume'] }, 'touchStrip.controls[1]'],
    ['too many controls', { controls: ['brightness', 'volume', 'mute', 'playPause', 'previous', 'next', 'next'] }, 'touchStrip.controls'],
    ['too many items', { items: Array.from({ length: 13 }, (_, i) => ({ ...back, id: `b${i}` })) }, 'touchStrip.items'],
    ['bad icon', { items: [{ ...back, icon: 'rocket' }] }, 'touchStrip.items[0].icon'],
    ['reserved id', { items: [{ ...back, id: 'volume' }] }, 'touchStrip.items[0].id'],
    ['reserved esc', { items: [{ ...back, id: 'esc' }] }, 'touchStrip.items[0].id'],
    ['duplicate id', { items: [back, back] }, 'touchStrip.items[1]'],
    ['unknown built-in', { items: ['siri'] }, 'touchStrip.items[0]'],
    ['slider kind', { items: [{ ...back, kind: 'slider' }] }, 'touchStrip.items[0].kind'],
    ['missing action', { items: [{ id: 'x', label: 'X' }] }, 'touchStrip.items[0].action'],
    ['bad action', { items: [{ id: 'x', label: 'X', action: { type: 'hotkey', keys: ['hyper'] } }] }, 'touchStrip.items[0].action'],
    ['long label', { items: [{ ...back, label: 'x'.repeat(25) }] }, 'touchStrip.items[0].label'],
    ['bad colour', { items: [{ ...back, background: 'red' }] }, 'touchStrip.items[0].background'],
    ['bad image', { items: [{ ...back, image: 'app:' }] }, 'touchStrip.items[0].image'],
    ['empty scrubber', { items: [{ id: 's', kind: 'scrubber', label: 'S', items: [] }] }, 'touchStrip.items[0].items'],
    ['scrubber entry without action', { items: [{ id: 's', kind: 'scrubber', label: 'S', items: [{ glyph: 'a' }] }] }, 'touchStrip.items[0].items[0].action'],
    ['scrubber with its own action', { items: [{ id: 's', kind: 'scrubber', label: 'S', action: { type: 'text', text: 'a' }, items: [{ glyph: 'a', action: { type: 'text', text: 'a' } }] }] }, 'touchStrip.items[0].action'],
    ['apps not an object', { apps: [] }, 'touchStrip.apps'],
    ['empty app key', { apps: { ' ': [back] } }, 'touchStrip.apps[" "]'],
    ['bad app item', { apps: { Safari: [{ ...back, icon: 'nope' }] } }, 'touchStrip.apps["Safari"][0].icon'],
  ];
  for (const [name, input, path] of bad) {
    it(`rejects ${name}`, () => {
      const { config, errors } = validate(input);
      assert.equal(config, undefined);
      assert.ok(errors.some((e) => e.path === path), JSON.stringify(errors));
    });
  }

  it('is validated as part of profile.json, and absent means "built-in defaults"', () => {
    const profile = { name: 'P', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [] }] };
    const plain = validateProfileConfig(profile);
    assert.ok(plain.ok);
    assert.equal(plain.config.touchStrip, undefined);
    const withStrip = validateProfileConfig({ ...profile, touchStrip: { escape: false } });
    assert.ok(withStrip.ok);
    assert.equal(withStrip.config.touchStrip?.escape, false);
    const broken = validateProfileConfig({ ...profile, touchStrip: { controls: ['x'] } });
    assert.ok(!broken.ok);
    assert.equal(broken.errors[0]?.path, 'touchStrip.controls[0]');
  });

  it('validates a key icon in profile.json', () => {
    const key = { id: 'k', slot: 0, label: 'K', action: { type: 'text', text: 'k' } };
    const ok = validateProfileConfig({ name: 'P', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [{ ...key, icon: 'star' }] }] });
    assert.ok(ok.ok);
    assert.equal(ok.config.pages[0]?.keys[0]?.icon, 'star');
    const bad = validateProfileConfig({ name: 'P', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [{ ...key, icon: '⭐' }] }] });
    assert.ok(!bad.ok);
    assert.equal(bad.errors[0]?.path, 'pages[0].keys[0].icon');
  });
});
