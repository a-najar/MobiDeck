import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { EMPTY_STRIP, composeStrip, stripImageKey, stripImageWants } from './compose.ts';
import type { ComposeInput, SliderState } from './compose.ts';
import { DEFAULT_STRIP_CONFIG, validateStripConfig } from './config.ts';
import type { SliderId, StripConfig } from './config.ts';
import { EMOJI } from './builtins.ts';

function strip(raw: unknown): StripConfig {
  const errors: never[] = [];
  const config = validateStripConfig(raw, 'touchStrip', errors);
  assert.ok(config, JSON.stringify(errors));
  return config;
}

const SLIDERS = new Map<SliderId, SliderState>([
  ['brightness', { value: 0.5, step: 0.0625 }],
  ['volume', { value: 0.42, step: 0.01 }],
]);

function input(overrides: Partial<ComposeInput> = {}): ComposeInput {
  return { config: DEFAULT_STRIP_CONFIG, platform: 'mac', app: null, images: new Map(), sliders: SLIDERS, ...overrides };
}

describe('composeStrip', () => {
  it('builds Esc, the fallback region and the default control strip, calm and with icons', () => {
    const { message, bindings, source } = composeStrip(input());
    assert.equal(source, 'fallback');
    assert.equal(message.type, 'strip');
    assert.equal(message.app, null);
    assert.deepEqual(message.escape, { kind: 'button', id: 'strip:esc', label: 'esc', icon: 'escape' });
    assert.equal(message.functionKeys, true);
    assert.deepEqual(message.items.map((i) => [i.id, i.icon]), [['strip:track-previous', 'previous'], ['strip:track-play', 'play-pause'], ['strip:track-next', 'next']]);
    assert.deepEqual(message.controls, [
      { kind: 'slider', id: 'strip:brightness', label: 'Brightness', icon: 'brightness', value: 0.5, step: 0.0625 },
      { kind: 'slider', id: 'strip:volume', label: 'Volume', icon: 'volume', value: 0.42, step: 0.01 },
      { kind: 'button', id: 'strip:mute', label: 'Mute', icon: 'mute' },
      { kind: 'button', id: 'strip:playPause', label: 'Play/Pause', icon: 'play-pause' },
    ]);
    const text = JSON.stringify(message);
    assert.ok(!text.includes('glyph') && !text.includes('background') && !text.includes('action'), text);
    assert.deepEqual(bindings.get('strip:esc'), { kind: 'action', action: { type: 'hotkey', keys: ['escape'] }, label: 'esc' });
    assert.deepEqual(bindings.get('strip:volume'), { kind: 'slider', slider: 'volume' });
    assert.deepEqual(bindings.get('strip:mute'), { kind: 'action', action: { type: 'media', command: 'mute' }, label: 'Mute' });
  });

  it('follows the frontmost app: built-in defaults, with the app name and icon', () => {
    const { message, source, bindings } = composeStrip(input({ app: { name: 'Safari', bundleId: 'com.apple.Safari' }, appImage: 'a'.repeat(64) }));
    assert.equal(source, 'built-in-app');
    assert.deepEqual(message.app, { name: 'Safari', image: 'a'.repeat(64) });
    assert.equal(message.items[0]?.id, 'strip:back');
    assert.equal(message.items[0]?.icon, 'back');
    const back = bindings.get('strip:back');
    assert.deepEqual(back?.kind === 'action' && back.action, { mac: { type: 'hotkey', keys: ['cmd', '['] }, windows: { type: 'hotkey', keys: ['alt', 'left'] } });
  });

  it('the emoji scrubber has the emoji icon, ≤64 glyph entries, each pressable as text', () => {
    const { message, bindings } = composeStrip(input({ app: { name: 'Messages', bundleId: 'com.apple.MobileSMS' } }));
    const scrubber = message.items[0];
    assert.ok(scrubber?.kind === 'scrubber');
    assert.equal(scrubber.id, 'strip:emoji');
    assert.equal(scrubber.icon, 'emoji');
    assert.equal(scrubber.items.length, EMOJI.length);
    assert.ok(scrubber.items.length >= 20 && scrubber.items.length <= 64);
    assert.deepEqual(scrubber.items[0], { id: 'strip:emoji/1', label: '', glyph: EMOJI[0] });
    assert.deepEqual(bindings.get('strip:emoji/1'), { kind: 'action', action: { type: 'text', text: EMOJI[0] }, label: EMOJI[0] });
    assert.equal(bindings.get('strip:emoji'), undefined, 'the scrubber itself is not pressable');
  });

  it('profile apps beat built-in defaults; then profile items; builtInApps:false skips the table', () => {
    const config = strip({
      items: [{ id: 'hello', label: 'Hello', action: { type: 'text', text: 'hello' } }],
      apps: { 'com.apple.Safari': [{ id: 'mine', label: 'Mine', icon: 'star', action: { type: 'text', text: 'x' } }] },
    });
    const safari = composeStrip(input({ config, app: { name: 'Safari', bundleId: 'com.apple.Safari' } }));
    assert.equal(safari.source, 'profile-app');
    assert.deepEqual(safari.message.items.map((i) => i.id), ['strip:mine']);
    const finder = composeStrip(input({ config, app: { name: 'Finder' } }));
    assert.equal(finder.source, 'built-in-app');
    const unknown = composeStrip(input({ config, app: { name: 'Calculator' } }));
    assert.equal(unknown.source, 'profile-items');
    assert.deepEqual(unknown.message.items, [{ kind: 'button', id: 'strip:hello', label: 'Hello', icon: 'text' }]);
    const noTable = composeStrip(input({ config: { ...config, builtInApps: false }, app: { name: 'Finder' } }));
    assert.equal(noTable.source, 'profile-items');
  });

  it('honours escape / functionKeys / controls order, drops unavailable sliders and duplicate built-ins', () => {
    const config = strip({ escape: false, functionKeys: false, controls: ['next', 'volume', 'brightness'], items: ['next', 'emoji'] });
    const { message, bindings } = composeStrip(input({ config, sliders: new Map([['volume', { value: 1, step: 0.01 }]]) }));
    assert.equal(message.escape, null);
    assert.equal(message.functionKeys, false);
    assert.equal(bindings.has('strip:esc'), false);
    assert.deepEqual(message.controls.map((c) => c.id), ['strip:next', 'strip:volume']);
    // "next" is already in the control strip, so the app region doesn't repeat that id.
    assert.deepEqual(message.items.map((i) => i.id), ['strip:emoji']);
  });

  it('user items: images from the profile resolution, explicit glyph kept, colour kept', () => {
    const config = strip({
      items: [
        { id: 'obs', label: 'OBS', glyph: '⏺', background: '#112233', image: '~/obs.png', action: { type: 'hotkey', keys: ['cmd', 'shift', 'r'] } },
        { id: 'open', label: 'Open', action: { type: 'openApp', app: 'Notes' } },
      ],
    });
    const images = new Map([[stripImageKey('items', 'obs'), 'b'.repeat(64)]]);
    const { message } = composeStrip(input({ config, images }));
    assert.deepEqual(message.items[0], { kind: 'button', id: 'strip:obs', label: 'OBS', glyph: '⏺', image: 'b'.repeat(64), background: '#112233' });
    // openApp: no derived icon (it gets the app's real icon as its image).
    assert.deepEqual(message.items[1], { kind: 'button', id: 'strip:open', label: 'Open' });
    assert.deepEqual(stripImageWants(config).map((w) => w.key), ['strip:items/obs', 'strip:items/open']);
  });

  it('disabled → an empty strip with no bindings', () => {
    const { message, bindings, source } = composeStrip(input({ config: { ...DEFAULT_STRIP_CONFIG, enabled: false } }));
    assert.deepEqual(message, EMPTY_STRIP);
    assert.equal(bindings.size, 0);
    assert.equal(source, 'disabled');
  });

  it('labels and counts stay within the spec limits', () => {
    for (const app of [null, { name: 'Safari' }, { name: 'Android Studio' }, { name: 'Notes' }, { name: 'Music' }]) {
      const { message } = composeStrip(input({ app }));
      assert.ok(message.items.length <= 12 && message.controls.length <= 6);
      for (const item of [...message.items, ...message.controls]) assert.ok(item.label.length <= 24, item.label);
    }
  });
});
