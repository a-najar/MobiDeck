import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { findKey, parseConfigText, toWireProfile, validateProfileConfig } from './config.ts';

type AnyRecord = Record<string, any>;

function baseProfile(): AnyRecord {
  return {
    name: 'Test',
    columns: 3,
    rows: 2,
    pages: [
      {
        id: 'main',
        name: 'Main',
        keys: [
          { id: 'k1', slot: 0, label: 'One', glyph: '⏺', background: '#C9303A', foreground: '#ffffff', action: { type: 'text', text: 'hi' } },
          { id: 'k2', slot: 5, label: '', action: { type: 'openUrl', url: 'https://example.com' } },
        ],
      },
    ],
  };
}

function errorsFor(profile: unknown): string[] {
  const r = validateProfileConfig(profile);
  return r.ok ? [] : r.errors.map((e) => `${e.path}: ${e.message}`);
}

function mutate(fn: (p: AnyRecord) => void): AnyRecord {
  const p = baseProfile();
  fn(p);
  return p;
}

function expectError(fn: (p: AnyRecord) => void, pathFragment: string): void {
  const errors = errorsFor(mutate(fn));
  assert.ok(errors.some((e) => e.includes(pathFragment)), `expected an error at ${pathFragment}, got ${JSON.stringify(errors)}`);
}

describe('validateProfileConfig', () => {
  it('accepts a valid profile', () => {
    assert.deepEqual(errorsFor(baseProfile()), []);
  });

  it('accepts the bundled example profile', () => {
    const path = fileURLToPath(new URL('../examples/profile.example.json', import.meta.url));
    const r = parseConfigText(readFileSync(path, 'utf8'));
    assert.deepEqual(r.ok ? [] : r.errors, []);
  });

  it('checks grid bounds', () => {
    expectError((p) => (p.columns = 0), 'columns');
    expectError((p) => (p.columns = 9), 'columns');
    expectError((p) => (p.rows = 7), 'rows');
    expectError((p) => (p.rows = 1.5), 'rows');
  });

  it('checks the profile name', () => {
    expectError((p) => (p.name = ''), 'name');
    expectError((p) => (p.name = 'x'.repeat(65)), 'name');
  });

  it('checks the page count (1..20)', () => {
    expectError((p) => (p.pages = []), 'pages');
    expectError((p) => (p.pages = Array.from({ length: 21 }, (_, i) => ({ id: `p${i}`, name: 'P', keys: [] }))), 'pages');
  });

  it('rejects duplicate page ids and bad page names', () => {
    expectError((p) => p.pages.push({ id: 'main', name: 'Again', keys: [] }), 'pages[1].id');
    expectError((p) => (p.pages[0].name = ''), 'pages[0].name');
  });

  it('rejects more keys than slots', () => {
    expectError((p) => {
      p.pages[0].keys = Array.from({ length: 7 }, (_, i) => ({ id: `k${i}`, slot: i % 6, label: '', action: { type: 'text', text: 'x' } }));
    }, 'pages[0].keys');
  });

  it('rejects key ids that are malformed or duplicated across pages', () => {
    expectError((p) => (p.pages[0].keys[0].id = 'has space'), 'keys[0].id');
    expectError((p) => (p.pages[0].keys[0].id = 'x'.repeat(65)), 'keys[0].id');
    expectError((p) => p.pages.push({ id: 'two', name: 'Two', keys: [{ id: 'k1', slot: 0, label: '', action: { type: 'text', text: 'x' } }] }), 'pages[1].keys[0].id');
  });

  it('rejects out-of-range and duplicated slots', () => {
    expectError((p) => (p.pages[0].keys[0].slot = 6), 'keys[0].slot');
    expectError((p) => (p.pages[0].keys[0].slot = -1), 'keys[0].slot');
    expectError((p) => (p.pages[0].keys[1].slot = 0), 'keys[1].slot');
  });

  it('allows the same slot on different pages', () => {
    const p = mutate((p) => p.pages.push({ id: 'two', name: 'Two', keys: [{ id: 'other', slot: 0, label: '', action: { type: 'text', text: 'x' } }] }));
    assert.deepEqual(errorsFor(p), []);
  });

  it('checks label, glyph and colours', () => {
    expectError((p) => (p.pages[0].keys[0].label = 'x'.repeat(25)), 'label');
    expectError((p) => delete p.pages[0].keys[0].label, 'label');
    expectError((p) => (p.pages[0].keys[0].glyph = 'abcde'), 'glyph');
    expectError((p) => (p.pages[0].keys[0].glyph = ''), 'glyph');
    expectError((p) => (p.pages[0].keys[0].background = 'red'), 'background');
    expectError((p) => (p.pages[0].keys[0].foreground = '#FFF'), 'foreground');
  });

  it('requires an action on every key', () => {
    expectError((p) => delete p.pages[0].keys[0].action, 'keys[0].action');
  });

  describe('actions', () => {
    const withAction = (action: unknown) => (p: AnyRecord) => (p.pages[0].keys[0].action = action);

    it('rejects unknown action types', () => {
      expectError(withAction({ type: 'launchMissiles' }), 'action');
    });

    it('validates hotkeys against the whitelist', () => {
      assert.deepEqual(errorsFor(mutate(withAction({ type: 'hotkey', keys: ['cmd', 'shift', '4'] }))), []);
      assert.deepEqual(errorsFor(mutate(withAction({ type: 'hotkey', keys: ['ctrl', 'F5'] }))), []);
      expectError(withAction({ type: 'hotkey', keys: ['cmd', 'semicolon'] }), 'action');
      expectError(withAction({ type: 'hotkey', keys: ['cmd', '"; do shell script "x'] }), 'action');
      expectError(withAction({ type: 'hotkey', keys: ['cmd', 'shift'] }), 'action');
      expectError(withAction({ type: 'hotkey', keys: ['a', 'b'] }), 'action');
      expectError(withAction({ type: 'hotkey', keys: ['cmd', 'cmd', 'a'] }), 'action');
      expectError(withAction({ type: 'hotkey', keys: [] }), 'action');
    });

    it('rejects platform-impossible hotkeys only inside that platform variant', () => {
      expectError(withAction({ windows: { type: 'hotkey', keys: ['win', 'd'] } }), 'action.windows');
      expectError(withAction({ windows: { type: 'hotkey', keys: ['ctrl', 'f20'] } }), 'action.windows');
      expectError(withAction({ mac: { type: 'hotkey', keys: ['f24'] } }), 'action.mac');
      // Shared action: allowed at config time, reported as unavailable at press time.
      assert.deepEqual(errorsFor(mutate(withAction({ type: 'hotkey', keys: ['cmd', 'd'] }))), []);
    });

    it('accepts only http(s) URLs', () => {
      expectError(withAction({ type: 'openUrl', url: 'file:///etc/passwd' }), 'action');
      expectError(withAction({ type: 'openUrl', url: 'javascript:alert(1)' }), 'action');
      expectError(withAction({ type: 'openUrl', url: 'not a url' }), 'action');
      expectError(withAction({ type: 'openUrl', url: 'https://example.com/\n' }), 'action');
    });

    it('validates openApp, media, text and shell', () => {
      expectError(withAction({ type: 'openApp', app: '' }), 'action');
      expectError(withAction({ type: 'openApp', app: 'Bad\nApp' }), 'action');
      expectError(withAction({ type: 'media', command: 'explode' }), 'action');
      expectError(withAction({ type: 'media', command: 'next', app: '' }), 'action');
      expectError(withAction({ type: 'text', text: '' }), 'action');
      expectError(withAction({ type: 'shell', command: '   ' }), 'action');
      assert.deepEqual(errorsFor(mutate(withAction({ type: 'media', command: 'next', app: 'Spotify' }))), []);
      assert.deepEqual(errorsFor(mutate(withAction({ type: 'shell', command: 'echo hi' }))), []);
    });

    it('limits multi nesting to depth 3', () => {
      const leaf = { type: 'text', text: 'x' };
      const nest = (depth: number): unknown => (depth === 0 ? leaf : { type: 'multi', actions: [nest(depth - 1)] });
      assert.deepEqual(errorsFor(mutate(withAction(nest(3)))), []);
      expectError(withAction(nest(4)), 'action');
      expectError(withAction({ type: 'multi', actions: [] }), 'action');
      expectError(withAction({ type: 'multi', actions: [leaf], delayMs: -1 }), 'action');
    });

    it('validates platform variants', () => {
      expectError(withAction({}), 'action');
      expectError(withAction({ mac: { mac: { type: 'text', text: 'x' } } }), 'action.mac');
      expectError(withAction({ mac: { type: 'bogus' } }), 'action.mac');
      assert.deepEqual(errorsFor(mutate(withAction({ mac: { type: 'openApp', app: 'Safari' } }))), []);
    });
  });
});

describe('toWireProfile', () => {
  it('strips actions and any unknown fields', () => {
    const raw = baseProfile();
    raw.pages[0].keys[0].secretNote = 'do not leak';
    raw.pages[0].internal = true;
    const r = validateProfileConfig(raw);
    assert.ok(r.ok);
    const wire = toWireProfile(r.config);
    const text = JSON.stringify(wire);
    assert.ok(!text.includes('action'), text);
    assert.ok(!text.includes('do not leak'));
    assert.ok(!text.includes('internal'));
    // v1.3: keys without image/icon get an icon derived from the action; an explicit glyph is kept.
    assert.deepEqual(wire.pages[0]?.keys[0], { id: 'k1', slot: 0, label: 'One', icon: 'text', glyph: '⏺', background: '#C9303A', foreground: '#ffffff' });
    assert.deepEqual(wire.pages[0]?.keys[1], { id: 'k2', slot: 5, label: '', icon: 'globe' });
  });

  it('strips actions from the bundled example', () => {
    const path = fileURLToPath(new URL('../examples/profile.example.json', import.meta.url));
    const r = parseConfigText(readFileSync(path, 'utf8'));
    assert.ok(r.ok);
    const text = JSON.stringify(toWireProfile(r.config));
    for (const leak of ['action', 'hotkey', 'openApp', 'https://']) assert.ok(!text.includes(leak), leak);
  });
});

describe('findKey', () => {
  it('finds keys across pages', () => {
    const r = validateProfileConfig(baseProfile());
    assert.ok(r.ok);
    assert.equal(findKey(r.config, 'k2')?.id, 'k2');
    assert.equal(findKey(r.config, 'nope'), undefined);
  });
});

describe('parseConfigText', () => {
  it('reports invalid JSON', () => {
    const r = parseConfigText('{ nope');
    assert.equal(r.ok, false);
  });
});

describe('key image (v1.1)', () => {
  const withImage = (image: unknown) => mutate((p) => (p.pages[0].keys[0].image = image));

  it('accepts a file path, app:<name> and null, and keeps them on the config key', () => {
    for (const image of ['~/icons/obs.png', '/abs/x.png', 'icons/x.ico', 'C:\\icons\\x.png', 'app:Spotify', 'app:/Applications/Spotify.app', null]) {
      const r = validateProfileConfig(withImage(image));
      assert.ok(r.ok, JSON.stringify(image));
      assert.equal(r.config.pages[0]?.keys[0]?.image, image);
    }
  });

  it('leaves image undefined when omitted (automatic openApp icon)', () => {
    const r = validateProfileConfig(baseProfile());
    assert.ok(r.ok);
    assert.equal('image' in (r.config.pages[0]?.keys[0] ?? {}), false);
  });

  it('rejects wrong types, empty strings, control chars, empty app names and over-long paths', () => {
    for (const image of [42, true, {}, [], '', '   ', 'a\nb', 'app:', 'app:   ', `app:${'x'.repeat(257)}`, `/${'x'.repeat(1024)}`]) {
      const errors = errorsFor(withImage(image));
      assert.ok(errors.some((e) => e.startsWith('pages[0].keys[0].image')), `${JSON.stringify(image)} → ${JSON.stringify(errors)}`);
    }
  });

  it('toWireProfile emits the resolved hash only, never the source', () => {
    const r = validateProfileConfig(withImage('~/secret/dir/obs.png'));
    assert.ok(r.ok);
    const hash = 'ab'.repeat(32);
    const wire = toWireProfile(r.config, new Map([['k1', hash]]));
    assert.equal(wire.pages[0]?.keys[0]?.image, hash);
    assert.equal(wire.pages[0]?.keys[1]?.image, undefined);
    assert.ok(!JSON.stringify(wire).includes('secret'));
    assert.ok(!JSON.stringify(toWireProfile(r.config)).includes('image'));
  });
});
