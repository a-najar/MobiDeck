// v1.4 profile.json fields: folders/hidden pages, toggle / live keys, gesture actions, followApps,
// snippets, the new action types — and what reaches the wire.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { keyIcon, toWireProfile, validateProfileConfig } from './config.ts';
import type { ConfigResult } from './config.ts';

type Raw = Record<string, unknown>;

function deck(keys: Raw[], extra: Raw = {}, pages: Raw[] = []): Raw {
  return { name: 'P', columns: 3, rows: 2, pages: [{ id: 'main', name: 'Main', keys }, ...pages], ...extra };
}

const text = (t: string): Raw => ({ type: 'text', text: t });

function errorsOf(result: ConfigResult): string[] {
  return result.ok ? [] : result.errors.map((e) => `${e.path}: ${e.message}`);
}

function expectError(input: Raw, pathPart: string): void {
  const errors = errorsOf(validateProfileConfig(input));
  assert.ok(errors.some((e) => e.includes(pathPart)), `expected an error at ${pathPart}, got ${JSON.stringify(errors)}`);
}

describe('v1.4 folders', () => {
  const folderPage = { id: 'f', name: 'Folder', hidden: true, keys: [{ id: 'f-back', slot: 0, label: 'Back', back: true }] };

  it('accepts a folder key that opens a hidden page with a back key, and puts it on the wire', () => {
    const r = validateProfileConfig(deck([{ id: 'open', slot: 0, label: 'Open', folder: 'f' }], {}, [folderPage]));
    assert.ok(r.ok, JSON.stringify(errorsOf(r)));
    const wire = toWireProfile(r.config);
    assert.equal(wire.pages[0]!.keys[0]!.folder, 'f');
    assert.equal(wire.pages[0]!.keys[0]!.icon, 'folder');
    assert.equal(wire.pages[1]!.hidden, true);
    assert.equal(wire.pages[1]!.keys[0]!.back, true);
    assert.equal(wire.pages[1]!.keys[0]!.icon, 'back');
    assert.equal(wire.pages[0]!.hidden, undefined);
  });

  it('rejects folders to unknown or visible pages, back keys on visible pages, and all-hidden decks', () => {
    expectError(deck([{ id: 'open', slot: 0, label: 'x', folder: 'nope' }]), 'keys[0].folder');
    expectError(deck([{ id: 'open', slot: 0, label: 'x', folder: 'main' }]), 'keys[0].folder');
    expectError(deck([{ id: 'b', slot: 0, label: 'x', back: true }]), 'keys[0].back');
    expectError(deck([{ id: 'b', slot: 0, label: 'x', back: false }]), 'keys[0].back');
    expectError({ name: 'P', columns: 1, rows: 1, pages: [{ ...folderPage }] }, 'pages');
    expectError(deck([], {}, [{ ...folderPage, hidden: 'yes' }]), 'pages[1].hidden');
  });

  it('folder/back keys cannot also have an action, live or gesture actions', () => {
    expectError(deck([{ id: 'o', slot: 0, label: 'x', folder: 'f', action: text('a') }], {}, [folderPage]), 'keys[0].folder');
    expectError(deck([{ id: 'o', slot: 0, label: 'x', folder: 'f', live: { source: 'cpu' } }], {}, [folderPage]), 'keys[0].live');
    expectError(deck([{ id: 'o', slot: 0, label: 'x', folder: 'f', holdAction: text('a') }], {}, [folderPage]), 'keys[0].holdAction');
  });
});

describe('v1.4 gestures', () => {
  it('holdAction / doubleAction are validated like actions and advertised as gestures', () => {
    const r = validateProfileConfig(deck([{ id: 'k', slot: 0, label: 'K', action: text('a'), holdAction: text('b'), doubleAction: text('c') }]));
    assert.ok(r.ok);
    assert.deepEqual(toWireProfile(r.config).pages[0]!.keys[0]!.gestures, ['hold', 'double']);
    const plain = validateProfileConfig(deck([{ id: 'k', slot: 0, label: 'K', action: text('a') }]));
    assert.ok(plain.ok);
    assert.equal(toWireProfile(plain.config).pages[0]!.keys[0]!.gestures, undefined);
    expectError(deck([{ id: 'k', slot: 0, label: 'K', action: text('a'), holdAction: { type: 'nope' } }]), 'keys[0].holdAction');
  });
});

describe('v1.4 toggle and live keys', () => {
  it('a toggle key needs no action, is flagged on the wire and gets an icon from its builtin', () => {
    const r = validateProfileConfig(deck([{ id: 't', slot: 0, label: 'Awake', toggle: { builtin: 'keepAwake', onLabel: 'Awake!' } }]));
    assert.ok(r.ok, JSON.stringify(errorsOf(r)));
    const key = toWireProfile(r.config).pages[0]!.keys[0]!;
    assert.equal(key.toggle, true);
    assert.equal(key.icon, 'coffee');
  });

  it('custom toggles need both on and off; toggle and action are exclusive', () => {
    assert.ok(validateProfileConfig(deck([{ id: 't', slot: 0, label: 'x', toggle: { on: text('on'), off: text('off'), onIcon: 'bell-off' } }])).ok);
    expectError(deck([{ id: 't', slot: 0, label: 'x', toggle: { on: text('on') } }]), 'keys[0].toggle');
    expectError(deck([{ id: 't', slot: 0, label: 'x', toggle: { builtin: 'mute', on: text('a'), off: text('b') } }]), 'keys[0].toggle');
    expectError(deck([{ id: 't', slot: 0, label: 'x', toggle: { builtin: 'warp' } }]), 'keys[0].toggle.builtin');
    expectError(deck([{ id: 't', slot: 0, label: 'x', toggle: { builtin: 'mute', onIcon: 'rocket' } }]), 'keys[0].toggle.onIcon');
    expectError(deck([{ id: 't', slot: 0, label: 'x', toggle: { builtin: 'mute' }, action: text('a') }]), 'keys[0].toggle');
  });

  it('live keys: sources, per-source options, optional action', () => {
    const r = validateProfileConfig(
      deck([
        { id: 'c', slot: 0, label: 'Clock', live: { source: 'clock', format: '12h', seconds: true } },
        { id: 'n', slot: 1, label: 'Now', live: { source: 'nowPlaying', artwork: false }, action: { type: 'media', command: 'playPause' } },
        { id: 'm', slot: 2, label: 'Mail', live: { source: 'unreadMail', app: 'Mail', intervalMs: 60000 } },
      ]),
    );
    assert.ok(r.ok, JSON.stringify(errorsOf(r)));
    assert.deepEqual(r.config.pages[0]!.keys[0]!.live, { source: 'clock', format: '12h', seconds: true });
    assert.deepEqual(toWireProfile(r.config).pages[0]!.keys.map((k) => k.icon), ['clock', 'music', 'mail']);
    expectError(deck([{ id: 'c', slot: 0, label: 'x', live: { source: 'weather' } }]), 'keys[0].live.source');
    expectError(deck([{ id: 'c', slot: 0, label: 'x', live: { source: 'cpu', format: '12h' } }]), 'keys[0].live.format');
    expectError(deck([{ id: 'c', slot: 0, label: 'x', live: { source: 'cpu', intervalMs: 10 } }]), 'keys[0].live.intervalMs');
    expectError(deck([{ id: 'c', slot: 0, label: 'x' }]), 'keys[0].action');
  });

  it('keyIcon prefers the author icon, then picture, then what the key is', () => {
    const r = validateProfileConfig(deck([{ id: 'c', slot: 0, label: 'x', icon: 'star', live: { source: 'cpu' } }]));
    assert.ok(r.ok);
    assert.equal(keyIcon(r.config.pages[0]!.keys[0]!), 'star');
  });
});

describe('v1.4 new action types', () => {
  it('meeting, snippet and pasteClip actions validate and derive icons', () => {
    const r = validateProfileConfig(
      deck(
        [
          { id: 'm', slot: 0, label: 'Hand', action: { type: 'meeting', command: 'raiseHand', app: 'zoom' } },
          { id: 's', slot: 1, label: 'Sig', action: { type: 'snippet', snippet: 'sig' } },
          { id: 'p', slot: 2, label: 'Clip', action: { type: 'pasteClip', index: 0 } },
        ],
        { snippets: [{ id: 'sig', name: 'Signature', text: 'Best, {date}' }] },
      ),
    );
    assert.ok(r.ok, JSON.stringify(errorsOf(r)));
    assert.deepEqual(toWireProfile(r.config).pages[0]!.keys.map((k) => k.icon), ['hand', 'snippet', 'clipboard']);
    expectError(deck([{ id: 'm', slot: 0, label: 'x', action: { type: 'meeting', command: 'dance' } }]), 'keys[0].action');
    expectError(deck([{ id: 'm', slot: 0, label: 'x', action: { type: 'meeting', command: 'leave', app: 'skype' } }]), 'keys[0].action');
    expectError(deck([{ id: 'p', slot: 0, label: 'x', action: { type: 'pasteClip', index: 20 } }]), 'keys[0].action');
  });

  it('snippet actions must name a snippet of the library (also inside multi and gestures)', () => {
    expectError(deck([{ id: 's', slot: 0, label: 'x', action: { type: 'snippet', snippet: 'nope' } }]), 'keys[0].action');
    expectError(
      deck([{ id: 's', slot: 0, label: 'x', action: text('a'), holdAction: { type: 'multi', actions: [{ type: 'snippet', snippet: 'nope' }] } }], { snippets: [] }),
      'keys[0].holdAction',
    );
  });

  it('delay steps are only valid inside a multi, bounded, and need a real step', () => {
    assert.ok(
      validateProfileConfig(deck([{ id: 'd', slot: 0, label: 'x', action: { type: 'multi', delayMs: 0, actions: [text('a'), { type: 'delay', ms: 500 }, text('b')] } }])).ok,
    );
    expectError(deck([{ id: 'd', slot: 0, label: 'x', action: { type: 'delay', ms: 5 } }]), 'keys[0].action');
    expectError(deck([{ id: 'd', slot: 0, label: 'x', action: { type: 'multi', actions: [{ type: 'delay', ms: 5 }] } }]), 'keys[0].action');
    expectError(deck([{ id: 'd', slot: 0, label: 'x', action: { type: 'multi', actions: [text('a'), { type: 'delay', ms: 10001 }] } }]), 'keys[0].action');
    const tooLong = Array.from({ length: 7 }, () => [text('a'), { type: 'delay', ms: 10000 }]).flat();
    expectError(deck([{ id: 'd', slot: 0, label: 'x', action: { type: 'multi', delayMs: 0, actions: tooLong.slice(0, 20) } }]), 'keys[0].action');
  });
});

describe('v1.4 followApps', () => {
  it('maps apps to pages (hidden pages allowed) with an optional default page', () => {
    const r = validateProfileConfig(
      deck([], { followApps: { apps: [{ match: 'Safari', page: 'web' }, { match: 'com.microsoft.VSCode', page: 'main' }], defaultPage: 'main' } }, [
        { id: 'web', name: 'Web', hidden: true, keys: [] },
      ]),
    );
    assert.ok(r.ok, JSON.stringify(errorsOf(r)));
    assert.deepEqual(r.config.followApps, {
      enabled: true,
      apps: [{ match: 'Safari', page: 'web' }, { match: 'com.microsoft.VSCode', page: 'main' }],
      defaultPage: 'main',
    });
  });

  it('rejects unknown pages, duplicate matches and bad shapes', () => {
    expectError(deck([], { followApps: { apps: [{ match: 'Safari', page: 'nope' }] } }), 'followApps.apps[0].page');
    expectError(deck([], { followApps: { apps: [{ match: 'Safari', page: 'main' }, { match: 'safari', page: 'main' }] } }), 'followApps.apps[1].match');
    expectError(deck([], { followApps: { apps: [], defaultPage: 'x' } }), 'followApps.defaultPage');
    expectError(deck([], { followApps: { enabled: 'yes' } }), 'followApps.enabled');
    expectError(deck([], { followApps: [] }), 'followApps');
  });
});
