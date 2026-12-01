// v1.4 (T2): editing multi-step actions and hold / double-tap actions — profile-editor transforms,
// the window's request check, and the deck service end to end (temp profile.json).

import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { toWireProfile, validateProfileConfig } from './config.ts';
import { applyEdit, parseEditRequest, serializeProfile } from './profile-editor.ts';
import type { EditOutcome } from './profile-editor.ts';
import { createDeckService } from './deck-service.ts';
import type { DeckService, DeckView } from './deck-service.ts';
import type { Platform } from './actions/types.ts';

const CALC = { name: 'Calculator', path: '/System/Applications/Calculator.app' };

function profile(): Record<string, any> {
  return {
    name: 'Deck',
    columns: 3,
    rows: 1,
    pages: [
      {
        id: 'main',
        name: 'Main',
        keys: [
          { id: 'copy', slot: 0, label: 'Copy', icon: 'copy', x_key: 1, action: { type: 'hotkey', keys: ['cmd', 'c'] } },
          { id: 'both', slot: 1, label: 'Both', action: { mac: { type: 'text', text: 'm' }, windows: { type: 'text', text: 'w' } } },
          { id: 'mute', slot: 2, label: 'Mute', toggle: { builtin: 'mute' } },
        ],
      },
      { id: 'more', name: 'More', hidden: true, keys: [{ id: 'back', slot: 0, label: 'Back', back: true }] },
    ],
  };
}

function ok(outcome: EditOutcome): Record<string, any> {
  if (!outcome.ok) assert.fail(outcome.message);
  assert.equal(validateProfileConfig(outcome.profile).ok, true);
  return outcome.profile as Record<string, any>;
}

const keyOf = (p: Record<string, any>, id: string): Record<string, any> =>
  p['pages'].flatMap((page: Record<string, any>) => page['keys']).find((k: Record<string, any>) => k['id'] === id);

describe('profile editor: gesture actions (T2)', () => {
  it('setGestureAction writes hold / double-tap and keeps the key’s face and unknown fields', () => {
    const after = ok(applyEdit(profile(), { kind: 'setGestureAction', keyId: 'copy', gesture: 'hold', action: { type: 'hotkey', keys: ['cmd', 'v'] } }, 'mac'));
    const key = keyOf(after, 'copy');
    assert.deepEqual(key['holdAction'], { type: 'hotkey', keys: ['cmd', 'v'] });
    assert.equal(key['icon'], 'copy');
    assert.equal(key['x_key'], 1);
    const result = validateProfileConfig(after);
    assert.ok(result.ok);
    if (result.ok) assert.deepEqual(toWireProfile(result.config).pages[0]?.keys[0]?.gestures, ['hold']);
  });

  it('a tap edit replaces only this computer’s side of a platform variant', () => {
    const after = ok(applyEdit(profile(), { kind: 'setGestureAction', keyId: 'both', gesture: 'tap', action: { type: 'text', text: 'new' }, label: '  New  label ' }, 'mac'));
    const key = keyOf(after, 'both');
    assert.deepEqual(key['action'], { mac: { type: 'text', text: 'new' }, windows: { type: 'text', text: 'w' } });
    assert.equal(key['label'], 'New label');
  });

  it('toggle keys can get gestures but not a tap action; back keys get neither', () => {
    const hold = ok(applyEdit(profile(), { kind: 'setGestureAction', keyId: 'mute', gesture: 'double', action: { type: 'media', command: 'mute' } }, 'mac'));
    assert.ok(keyOf(hold, 'mute')['doubleAction']);
    const tap = applyEdit(profile(), { kind: 'setGestureAction', keyId: 'mute', gesture: 'tap', action: { type: 'media', command: 'mute' } }, 'mac');
    assert.equal(tap.ok, false);
    const back = applyEdit(profile(), { kind: 'setGestureAction', keyId: 'back', gesture: 'hold', action: { type: 'media', command: 'mute' } }, 'mac');
    assert.equal(back.ok, false);
    if (!back.ok) assert.match(back.message, /Folder and back keys/);
  });

  it('clearGestureAction removes it, and the phone stops being told about it', () => {
    const withHold = ok(applyEdit(profile(), { kind: 'setGestureAction', keyId: 'copy', gesture: 'hold', action: { type: 'media', command: 'mute' } }, 'mac'));
    const cleared = ok(applyEdit(withHold, { kind: 'clearGestureAction', keyId: 'copy', gesture: 'hold' }, 'mac'));
    assert.equal(keyOf(cleared, 'copy')['holdAction'], undefined);
    const result = validateProfileConfig(cleared);
    assert.ok(result.ok);
    if (result.ok) assert.equal(toWireProfile(result.config).pages[0]?.keys[0]?.gestures, undefined);
  });

  it('a label that is too long is refused', () => {
    const r = applyEdit(profile(), { kind: 'setGestureAction', keyId: 'copy', gesture: 'tap', action: { type: 'media', command: 'mute' }, label: 'x'.repeat(40) }, 'mac');
    assert.equal(r.ok, false);
  });
});

describe('parseEditRequest: steps and gestures (T2)', () => {
  it('accepts setSteps / addSteps / clearGestureAction', () => {
    assert.deepEqual(parseEditRequest({ kind: 'setSteps', keyId: 'k', gesture: 'hold', delayMs: 0, steps: [{ keep: 0 }, { delay: 5 }] }), {
      kind: 'setSteps', keyId: 'k', gesture: 'hold', delayMs: 0, steps: [{ keep: 0 }, { delay: 5 }],
    });
    assert.deepEqual(parseEditRequest({ kind: 'addSteps', pageId: 'main', slot: 2, label: 'Go', delayMs: 100, steps: [{ entryId: 'mute' }] }), {
      kind: 'addSteps', pageId: 'main', slot: 2, label: 'Go', delayMs: 100, steps: [{ entryId: 'mute', params: {} }],
    });
    assert.deepEqual(parseEditRequest({ kind: 'clearGestureAction', keyId: 'k', gesture: 'double' }), { kind: 'clearGestureAction', keyId: 'k', gesture: 'double' });
  });

  it('never accepts a raw action from the window', () => {
    for (const bad of [
      { kind: 'setGestureAction', keyId: 'k', gesture: 'hold', action: { type: 'shell', command: 'x' } },
      { kind: 'setSteps', keyId: 'k', gesture: 'hold', delayMs: 0, steps: [{ type: 'shell', command: 'x' }] },
      { kind: 'setSteps', keyId: 'k', gesture: 'hold', delayMs: 0, steps: [{ action: { type: 'shell', command: 'x' } }] },
      { kind: 'setSteps', keyId: 'k', gesture: 'swipe', delayMs: 0, steps: [{ keep: 0 }] },
      { kind: 'setSteps', keyId: 'k', gesture: 'tap', delayMs: 10_001, steps: [{ keep: 0 }] },
      { kind: 'setSteps', keyId: 'k', gesture: 'tap', delayMs: 0, steps: [] },
      { kind: 'setSteps', keyId: 'k', gesture: 'tap', delayMs: 0, steps: [{ keep: 0 }], label: 'a\u0007' },
      { kind: 'addSteps', pageId: 'main', label: 'x', delayMs: 0, steps: [{ keep: 0 }] },
      { kind: 'addSteps', pageId: 'main', delayMs: 0, steps: [{ delay: 1 }] },
      { kind: 'clearGestureAction', keyId: 'k', gesture: 'tap' },
    ]) assert.equal(parseEditRequest(bad), undefined, JSON.stringify(bad));
  });
});

describe('deck service: steps editor (T2)', () => {
  const dirs: string[] = [];
  afterEach(() => {
    for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
  });

  function setup(platform: Platform = 'mac'): { path: string; service: DeckService; deck: DeckView } {
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-steps-'));
    dirs.push(dir);
    const path = join(dir, 'profile.json');
    writeFileSync(path, serializeProfile(profile()), { mode: 0o600 });
    const service = createDeckService({ profilePath: path, platform, findApp: (p) => (p === CALC.path ? CALC : undefined), imageHashes: () => new Map() });
    const loaded = service.load();
    if (!loaded.ok) assert.fail(loaded.message);
    return { path, service, deck: loaded.deck };
  }

  const onDisk = (path: string): Record<string, any> => JSON.parse(readFileSync(path, 'utf8'));

  it('turns a key into a multi-step key, keeping its current action as a step', () => {
    const { path, service, deck } = setup();
    const r = service.apply({ kind: 'setSteps', keyId: 'copy', gesture: 'tap', delayMs: 50, steps: [{ keep: 0 }, { delay: 200 }, { entryId: 'shortcut', params: { keys: ['cmd', 'v'] } }] }, deck.revision);
    if (!r.ok) assert.fail(r.message);
    assert.deepEqual(keyOf(onDisk(path), 'copy')['action'], {
      type: 'multi',
      delayMs: 50,
      actions: [{ type: 'hotkey', keys: ['cmd', 'c'] }, { type: 'delay', ms: 200 }, { mac: { type: 'hotkey', keys: ['cmd', 'v'] } }],
    });
    const view = r.deck.pages[0]?.keys[0];
    assert.equal(view?.steps, 3);
    assert.equal(view?.icon, 'copy', 'the chosen icon stays');

    const steps = service.keySteps('copy', 'tap');
    assert.ok(steps.ok);
    if (steps.ok) {
      assert.equal(steps.view.delayMs, 50);
      assert.deepEqual(steps.view.steps.map((s) => (s.kind === 'delay' ? `pause ${s.ms}` : s.detail)), ['⌘C', 'pause 200', '⌘V']);
    }
  });

  it('reorders and deletes by keeping steps in a new order', () => {
    const { path, service, deck } = setup();
    const first = service.apply({ kind: 'setSteps', keyId: 'copy', gesture: 'tap', delayMs: 0, steps: [{ keep: 0 }, { entryId: 'mute' }, { entryId: 'play-pause' }] }, deck.revision);
    if (!first.ok) assert.fail(first.message);
    const second = service.apply({ kind: 'setSteps', keyId: 'copy', gesture: 'tap', delayMs: 0, steps: [{ keep: 2 }, { keep: 0 }] }, first.deck.revision);
    if (!second.ok) assert.fail(second.message);
    assert.deepEqual(keyOf(onDisk(path), 'copy')['action']['actions'], [{ type: 'media', command: 'playPause' }, { type: 'hotkey', keys: ['cmd', 'c'] }]);
  });

  it('sets hold and double-tap actions (one step = a plain action), shows them, and clears them', () => {
    const { path, service, deck } = setup();
    const hold = service.apply({ kind: 'setSteps', keyId: 'copy', gesture: 'hold', delayMs: 100, steps: [{ appPath: CALC.path }] }, deck.revision);
    if (!hold.ok) assert.fail(hold.message);
    assert.deepEqual(keyOf(onDisk(path), 'copy')['holdAction'], { mac: { type: 'openApp', app: CALC.path } });
    const dbl = service.apply({ kind: 'setSteps', keyId: 'copy', gesture: 'double', delayMs: 100, steps: [{ entryId: 'mute' }, { entryId: 'next-track' }] }, hold.deck.revision);
    if (!dbl.ok) assert.fail(dbl.message);
    const view = dbl.deck.pages[0]?.keys[0];
    assert.deepEqual(view?.gestures, ['hold', 'double']);
    assert.deepEqual(view?.holdAction, { title: 'Open', detail: 'Calculator', icon: 'window' });
    assert.deepEqual(view?.doubleAction, { title: 'Multiple steps', detail: '2 steps', icon: 'command' });

    const cleared = service.apply({ kind: 'clearGestureAction', keyId: 'copy', gesture: 'hold' }, dbl.deck.revision);
    if (!cleared.ok) assert.fail(cleared.message);
    assert.deepEqual(cleared.deck.pages[0]?.keys[0]?.gestures, ['double']);
    assert.equal(keyOf(onDisk(path), 'copy')['holdAction'], undefined);
  });

  it('adds a new multi-step key on the page', () => {
    const { path, service, deck } = setup();
    const page = service.apply({ kind: 'addPage', name: 'Two' }, deck.revision);
    if (!page.ok) assert.fail(page.message);
    const r = service.apply({ kind: 'addSteps', pageId: 'two', label: 'Copy & paste', delayMs: 100, steps: [{ entryId: 'shortcut', params: { keys: ['cmd', 'c'] } }, { delay: 50 }, { entryId: 'shortcut', params: { keys: ['cmd', 'v'] } }] }, page.deck.revision);
    if (!r.ok) assert.fail(r.message);
    assert.equal(r.keyId, 'multi-copy-paste');
    const key = keyOf(onDisk(path), 'multi-copy-paste');
    assert.equal(key['label'], 'Copy & paste');
    assert.equal(key['action']['type'], 'multi');
    assert.equal(key['action']['actions'].length, 3);
  });

  it('refuses invalid step lists with a message and writes nothing', () => {
    const { path, service, deck } = setup();
    const before = readFileSync(path, 'utf8');
    for (const request of [
      { kind: 'setSteps', keyId: 'copy', gesture: 'tap', delayMs: 0, steps: [{ delay: 100 }] },
      { kind: 'setSteps', keyId: 'copy', gesture: 'tap', delayMs: 0, steps: [{ keep: 5 }] },
      { kind: 'setSteps', keyId: 'mute', gesture: 'tap', delayMs: 0, steps: [{ entryId: 'mute' }] },
      { kind: 'setSteps', keyId: 'gone', gesture: 'hold', delayMs: 0, steps: [{ entryId: 'mute' }] },
      { kind: 'setSteps', keyId: 'copy', gesture: 'hold', delayMs: 0, steps: [{ appPath: '/Applications/Other.app' }] },
    ]) {
      const r = service.apply(request, deck.revision);
      assert.equal(r.ok, false, JSON.stringify(request));
    }
    assert.equal(readFileSync(path, 'utf8'), before);
  });

  it('key views mark locked taps and keys without gestures', () => {
    const { deck } = setup();
    const keys = deck.pages.flatMap((p) => p.keys);
    assert.equal(keys.find((k) => k.id === 'mute')?.tapLocked, true);
    assert.equal(keys.find((k) => k.id === 'mute')?.noGestures, undefined);
    assert.equal(keys.find((k) => k.id === 'back')?.noGestures, true);
    assert.equal(keys.find((k) => k.id === 'copy')?.tapLocked, undefined);
  });

  it('describeStep checks a new step; keySteps refuses unknown input', () => {
    const { service } = setup();
    assert.deepEqual(service.describeStep({ entryId: 'mute' }), { ok: true, step: { kind: 'action', title: 'Mute', icon: 'mute' } });
    assert.equal(service.describeStep({ keep: 0 }).ok, false);
    assert.equal(service.describeStep({ type: 'shell', command: 'x' }).ok, false);
    assert.equal(service.keySteps('copy', 'swipe').ok, false);
    assert.equal(service.keySteps(42, 'tap').ok, false);
    assert.equal(setup('unsupported').service.describeStep({ entryId: 'mute' }).ok, false);
  });

  it('the catalogue view carries the multi-step limits', () => {
    const { service } = setup();
    assert.deepEqual(service.actionCatalog().multiStep, { maxSteps: 20, maxDelayMs: 10_000, maxStepDelayMs: 10_000, maxTotalDelayMs: 60_000, defaultDelayMs: 100 });
  });
});
