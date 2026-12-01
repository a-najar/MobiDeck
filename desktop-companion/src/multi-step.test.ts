import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  assembleSteps,
  describeAction,
  describeStep,
  gestureBlocker,
  loadKeySteps,
  mergeForPlatform,
  parseStepRequest,
  parseStepRequests,
  stepsOf,
} from './multi-step.ts';
import type { StepBuildContext, StepRequest } from './multi-step.ts';
import type { Action } from './actions/types.ts';
import { validateProfileConfig } from './config.ts';
import type { ProfileConfig } from './config.ts';
import { buildCommands } from './actions/build-commands.ts';

const CALC = { name: 'Calculator', path: '/System/Applications/Calculator.app' };

function ctx(platform: 'mac' | 'windows' = 'mac'): StepBuildContext {
  return { platform, findPickedPath: () => undefined, findApp: (p) => (p === CALC.path ? CALC : undefined) };
}

const COPY: Action = { type: 'hotkey', keys: ['cmd', 'c'] };
const PASTE: Action = { type: 'hotkey', keys: ['cmd', 'v'] };

function built(requests: StepRequest[], delayMs = 100, current: Action[] = []): Action {
  const result = assembleSteps(requests, delayMs, current, ctx());
  if (!result.ok) assert.fail(result.message);
  return result.action;
}

function refused(requests: StepRequest[], pattern: RegExp, delayMs = 100, current: Action[] = []): void {
  const result = assembleSteps(requests, delayMs, current, ctx());
  assert.equal(result.ok, false);
  if (!result.ok) assert.match(result.message, pattern);
}

describe('multi-step: assembling steps from the window', () => {
  it('builds a multi from catalogue entries, kept steps, apps and pauses, in the given order', () => {
    const action = built(
      [{ keep: 1 }, { delay: 250 }, { entryId: 'open-website', params: { url: 'example.com' } }, { appPath: CALC.path }, { keep: 0 }],
      50,
      [COPY, PASTE],
    );
    assert.deepEqual(action, {
      type: 'multi',
      delayMs: 50,
      actions: [
        PASTE,
        { type: 'delay', ms: 250 },
        { type: 'openUrl', url: 'https://example.com/' },
        { mac: { type: 'openApp', app: CALC.path } },
        COPY,
      ],
    });
  });

  it('the built multi runs like a hand-written one: pauses add to the step delay', () => {
    const action = built([{ entryId: 'play-pause', params: {} }, { delay: 300 }, { entryId: 'next-track', params: {} }], 100);
    const commands = buildCommands(action, 'mac');
    assert.ok(commands.ok);
    if (commands.ok) assert.deepEqual(commands.commands.map((c) => c.delayBeforeMs ?? 0), [0, 400]);
  });

  it('one step without pauses stays a plain action (no multi wrapper)', () => {
    assert.deepEqual(built([{ entryId: 'type-text', params: { text: 'hi' } }]), { type: 'text', text: 'hi' });
    assert.deepEqual(built([{ keep: 0 }], 100, [COPY]), COPY);
  });

  it('refuses empty lists, pause-only lists, too many steps and out-of-range pauses', () => {
    refused([], /at least one step/);
    refused([{ delay: 100 }], /not only pauses/);
    refused(Array.from({ length: 21 }, () => ({ entryId: 'mute', params: {} })), /at most 20 steps/);
    refused([{ entryId: 'mute', params: {} }, { delay: 10_001 }], /Step 2: a pause must be 0–10000 ms/);
    refused([{ entryId: 'mute', params: {} }], /pause between steps/, -1);
    refused([{ entryId: 'mute', params: {} }], /pause between steps/, 10_001);
    // 7 pauses of 10 s: over the 60 s total.
    refused([{ entryId: 'mute', params: {} }, ...Array.from({ length: 7 }, () => ({ delay: 10_000 }))], /at most 60 s/, 0);
  });

  it('names the failing step, and never builds what the catalogue refuses', () => {
    refused([{ entryId: 'mute', params: {} }, { entryId: 'type-text', params: {} }], /^Step 2: Enter the text/);
    refused([{ entryId: 'nope', params: {} }], /^Step 1: That action is not in the list/);
    refused([{ appPath: '/Applications/Evil.app' }], /not in the list of installed apps/);
    refused([{ keep: 3 }], /Step 1 no longer exists/, 100, [COPY]);
  });

  it('a kept multi may be nested, but not deeper than the validator allows', () => {
    const inner: Action = { type: 'multi', delayMs: 0, actions: [COPY] };
    const twoDeep: Action = { type: 'multi', delayMs: 0, actions: [inner] };
    const threeDeep: Action = { type: 'multi', delayMs: 0, actions: [twoDeep] };
    assert.equal(built([{ keep: 0 }, { keep: 1 }], 0, [inner, PASTE]).type, 'multi');
    refused([{ keep: 0 }, { keep: 1 }], /nested at most 3 deep/, 0, [threeDeep, PASTE]);
  });
});

describe('multi-step: reading a key', () => {
  it('a multi lists its steps; a plain action is one step; nothing is no steps', () => {
    assert.deepEqual(stepsOf({ type: 'multi', delayMs: 40, actions: [COPY, { type: 'delay', ms: 5 }, PASTE] }, 'mac'), {
      steps: [COPY, { type: 'delay', ms: 5 }, PASTE],
      delayMs: 40,
    });
    assert.deepEqual(stepsOf(COPY, 'mac'), { steps: [COPY], delayMs: 100 });
    assert.deepEqual(stepsOf(undefined, 'mac'), { steps: [], delayMs: 100 });
  });

  it('a platform variant shows this computer’s side only', () => {
    const variant: Action = { mac: { type: 'multi', delayMs: 0, actions: [COPY, PASTE] }, windows: { type: 'text', text: 'x' } };
    assert.equal(stepsOf(variant, 'mac').steps.length, 2);
    assert.deepEqual(stepsOf(variant, 'windows').steps, [{ type: 'text', text: 'x' }]);
    assert.deepEqual(stepsOf({ windows: COPY }, 'mac').steps, []);
  });

  it('mergeForPlatform keeps the other platform’s side', () => {
    const variant: Action = { mac: COPY, windows: { type: 'text', text: 'x' } };
    assert.deepEqual(mergeForPlatform(variant, PASTE, 'mac'), { mac: PASTE, windows: { type: 'text', text: 'x' } });
    assert.deepEqual(mergeForPlatform(variant, { mac: PASTE }, 'mac'), { mac: PASTE }, 'a new variant replaces the old one');
    assert.deepEqual(mergeForPlatform(COPY, PASTE, 'mac'), PASTE);
    assert.deepEqual(mergeForPlatform(undefined, PASTE, 'windows'), PASTE);
  });

  it('loadKeySteps describes the steps of tap / hold / double-tap, and refuses navigation keys', () => {
    const result = validateProfileConfig({
      name: 'D', columns: 2, rows: 1,
      pages: [
        { id: 'main', name: 'Main', keys: [
          { id: 'k', slot: 0, label: 'K', action: { type: 'multi', delayMs: 20, actions: [COPY, { type: 'delay', ms: 300 }, PASTE] }, holdAction: { type: 'openUrl', url: 'https://example.com' } },
          { id: 'f', slot: 1, label: 'F', folder: 'more' },
        ] },
        { id: 'more', name: 'More', hidden: true, keys: [{ id: 'b', slot: 0, label: 'Back', back: true }] },
      ],
    });
    if (!result.ok) assert.fail(JSON.stringify(result.errors));
    const config: ProfileConfig = result.config;
    const tap = loadKeySteps(config, 'k', 'tap', 'mac');
    assert.ok(tap.ok);
    if (tap.ok) {
      assert.equal(tap.view.delayMs, 20);
      assert.deepEqual(tap.view.steps, [
        { kind: 'action', title: 'Shortcut', detail: '⌘C', icon: 'copy' },
        { kind: 'delay', ms: 300 },
        { kind: 'action', title: 'Shortcut', detail: '⌘V', icon: 'paste' },
      ]);
    }
    const hold = loadKeySteps(config, 'k', 'hold', 'mac');
    assert.ok(hold.ok && hold.view.steps.length === 1);
    const double = loadKeySteps(config, 'k', 'double', 'mac');
    assert.ok(double.ok && double.view.steps.length === 0);
    assert.equal(loadKeySteps(config, 'f', 'hold', 'mac').ok, false);
    assert.equal(loadKeySteps(config, 'missing', 'tap', 'mac').ok, false);
  });

  it('a toggle key’s tap is locked, its gestures are not', () => {
    const key = { id: 't', slot: 0, label: 'T', toggle: { builtin: 'mute' as const } };
    assert.match(gestureBlocker(key as never, 'tap') ?? '', /switches it on and off/);
    assert.equal(gestureBlocker(key as never, 'hold'), undefined);
  });
});

describe('multi-step: describing actions', () => {
  it('gives a short title, detail and icon, never the raw action', () => {
    assert.deepEqual(describeAction(COPY, 'mac'), { title: 'Shortcut', detail: '⌘C', icon: 'copy' });
    assert.deepEqual(describeAction({ type: 'hotkey', keys: ['ctrl', 'c'] }, 'windows'), { title: 'Shortcut', detail: 'Ctrl+C', icon: 'copy' });
    assert.deepEqual(describeAction({ type: 'openUrl', url: 'https://www.example.com/a?b' }, 'mac'), { title: 'Open website', detail: 'example.com', icon: 'globe' });
    assert.deepEqual(describeAction({ type: 'openApp', app: '/Applications/Safari.app' }, 'mac'), { title: 'Open', detail: 'Safari', icon: 'window' });
    assert.deepEqual(describeAction({ type: 'media', command: 'playPause' }, 'mac'), { title: 'Play/Pause', icon: 'play-pause' });
    assert.equal(describeAction({ type: 'text', text: 'line one\nline two' }, 'mac').detail, 'line one');
    assert.equal(describeAction({ type: 'shell', command: 'x'.repeat(100) }, 'mac').detail?.length, 48);
    assert.deepEqual(describeAction({ type: 'multi', delayMs: 0, actions: [COPY, { type: 'delay', ms: 1 }, PASTE] }, 'mac').detail, '2 steps');
    assert.deepEqual(describeAction({ windows: COPY }, 'mac'), { title: 'Not available on this computer', detail: 'Windows only' });
    assert.equal(describeAction({ type: 'pasteClip', index: 0 }, 'mac').detail, '#1');
  });

  it('describeStep builds and describes a new step, with the catalogue’s error otherwise', () => {
    assert.deepEqual(describeStep({ entryId: 'mute', params: {} }, ctx()), { ok: true, step: { kind: 'action', title: 'Mute', icon: 'mute' } });
    assert.deepEqual(describeStep({ delay: 200 }, ctx()), { ok: true, step: { kind: 'delay', ms: 200 } });
    assert.deepEqual(describeStep({ appPath: CALC.path }, ctx('windows')).ok, true);
    const bad = describeStep({ entryId: 'open-website', params: {} }, ctx());
    assert.equal(bad.ok, false);
  });
});

describe('multi-step: IPC input', () => {
  it('accepts exactly the four step shapes', () => {
    assert.deepEqual(parseStepRequest({ keep: 2 }), { keep: 2 });
    assert.deepEqual(parseStepRequest({ delay: 0 }), { delay: 0 });
    assert.deepEqual(parseStepRequest({ appPath: CALC.path }), { appPath: CALC.path });
    assert.deepEqual(parseStepRequest({ entryId: 'mute' }), { entryId: 'mute', params: {} });
    assert.deepEqual(parseStepRequest({ entryId: 'type-text', params: { text: 'a' } }), { entryId: 'type-text', params: { text: 'a' } });
  });

  it('rejects raw actions, extra fields and bad values', () => {
    for (const bad of [
      { type: 'shell', command: 'rm -rf /' },
      { action: { type: 'shell', command: 'x' } },
      { entryId: 'mute', action: {} },
      { entryId: 'mute', params: { action: { type: 'shell' } } },
      { keep: -1 },
      { keep: 1.5 },
      { keep: 1, delay: 2 },
      { delay: 10_001 },
      { delay: '5' },
      { appPath: '' },
      { appPath: 'a\nb' },
      { entryId: 'bad id!' },
      null,
      [],
      'mute',
    ]) assert.equal(parseStepRequest(bad), undefined, JSON.stringify(bad));
    assert.equal(parseStepRequests([]), undefined);
    assert.equal(parseStepRequests(Array.from({ length: 21 }, () => ({ delay: 1 }))), undefined);
    assert.equal(parseStepRequests([{ delay: 1 }, { nope: 1 }]), undefined);
    assert.equal(parseStepRequests('x'), undefined);
  });
});
