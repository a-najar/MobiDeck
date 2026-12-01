// Switcher, deck file export/import and the window-facing manager, against a temp data dir
// holding a copy of the example profile. Nothing runs: shell/openApp actions are only listed.

import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { copyFileSync, existsSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createProfileStore } from './store.ts';
import { createProfileSwitcher } from './switcher.ts';
import type { ManagedProfileSwitcher } from './switcher.ts';
import { createProfileManager, IMPORT_TOKEN_TTL_MS } from './manager.ts';
import { deckFileName, exportDeck } from './export.ts';
import { previewImport } from './import.ts';
import { parseDeckBundle } from './bundle.ts';
import { encodeRgbaPng, sha256Hex } from '../images/png.ts';
import type { ProfileConfig } from '../config.ts';

const EXAMPLE = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'examples', 'profile.example.json');
const dirs: string[] = [];
afterEach(() => {
  for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
});

function home(): string {
  const dir = mkdtempSync(join(tmpdir(), 'mobideck-decks-'));
  dirs.push(dir);
  copyFileSync(EXAMPLE, join(dir, 'profile.json'));
  return dir;
}

const png = encodeRgbaPng(4, 4, new Uint8Array(64).fill(7));
const pngHash = sha256Hex(png);

function setup(dir = home()) {
  const store = createProfileStore(dir);
  let active: string | undefined;
  const activated: Array<{ id: string; config: ProfileConfig }> = [];
  const switcher = createProfileSwitcher({
    store,
    getActive: () => active,
    setActive: (id) => {
      active = id;
    },
    activate: async (id, config) => {
      activated.push({ id, config });
    },
  });
  let clock = 1_000_000;
  const loads: string[] = [];
  const manager = createProfileManager({
    store,
    switcher,
    now: () => new Date(clock),
    loadImage: async (spec) => {
      loads.push(spec);
      if (spec.includes('missing')) throw new Error('file not found');
      return png;
    },
  });
  return { dir, store, switcher, manager, activated, loads, getActive: () => active, tick: (ms: number) => (clock += ms) };
}

function notifications(switcher: ManagedProfileSwitcher): { count: number } {
  const counter = { count: 0 };
  switcher.subscribe(() => counter.count++);
  return counter;
}

describe('profile switcher (global active deck)', () => {
  it('starts on the default deck and switches, persisting and publishing', async () => {
    const { switcher, manager, activated, getActive } = setup();
    const seen = notifications(switcher);
    assert.equal(switcher.activeId(), 'default');
    const created = manager.create('Coding');
    assert.ok(created.ok);
    assert.equal(seen.count, 1, 'the list changed');
    assert.deepEqual(switcher.list(), [
      { id: 'default', name: 'My Deck' },
      { id: 'coding', name: 'Coding' },
    ]);

    assert.deepEqual(await switcher.select('coding'), { ok: true });
    assert.equal(switcher.activeId(), 'coding');
    assert.equal(getActive(), 'coding');
    assert.equal(activated.at(-1)!.config.name, 'Coding');
    assert.equal(seen.count, 2);

    assert.deepEqual(await switcher.select('coding'), { ok: true }, 'selecting the active deck is a no-op');
    assert.equal(activated.length, 1);

    assert.deepEqual(await switcher.select('default'), { ok: true });
    assert.equal(getActive(), undefined, 'the default deck is stored as "no activeProfile"');
  });

  it('answers UNKNOWN_PROFILE for unknown or malformed ids and FAILED for a broken deck', async () => {
    const { switcher, dir } = setup();
    assert.equal((await switcher.select('nope')).ok, false);
    const unknown = await switcher.select('../profile');
    assert.ok(!unknown.ok && unknown.code === 'UNKNOWN_PROFILE');
    createProfileStore(dir).create('Will break');
    writeFileSync(join(dir, 'profiles', 'will-break.json'), '{ "name": "Will break" }');
    const broken = await switcher.select('will-break');
    assert.ok(!broken.ok && broken.code === 'FAILED');
    assert.equal(switcher.activeId(), 'default');
    assert.equal(switcher.list().some((p) => p.id === 'will-break'), false, 'invalid decks are not offered');
  });

  it('serialises quick switches', async () => {
    const { switcher, manager, activated } = setup();
    manager.create('A');
    manager.create('B');
    const results = await Promise.all([switcher.select('a'), switcher.select('b'), switcher.select('a')]);
    assert.ok(results.every((r) => r.ok));
    assert.deepEqual(
      activated.map((a) => a.id),
      ['a', 'b', 'a'],
    );
    assert.equal(switcher.activeId(), 'a');
  });

  it('falls back to the default deck when the active file disappears', async () => {
    const { switcher, manager, store, dir } = setup();
    manager.create('Gone');
    await switcher.select('gone');
    assert.equal(switcher.activePath(), join(dir, 'profiles', 'gone.json'));
    rmSync(store.pathFor('gone')!);
    assert.equal(switcher.activeId(), 'default');
    assert.equal(switcher.activePath(), join(dir, 'profile.json'));
  });
});

describe('deck manager (window)', () => {
  it('renames, duplicates and deletes; deleting the active deck switches to the default first', async () => {
    const { manager, switcher, activated } = setup();
    const a = manager.create('Stream');
    assert.ok(a.ok);
    await manager.select(a.id);
    assert.equal(manager.view().active, 'stream');
    assert.ok(manager.rename('stream', 'Streaming').ok);
    assert.equal(manager.view().profiles.find((p) => p.id === 'stream')!.name, 'Streaming');
    const dup = manager.duplicate('stream', 'Streaming copy');
    assert.ok(dup.ok);
    assert.equal(manager.view().profiles.length, 3);

    assert.ok((await manager.remove('stream')).ok);
    assert.equal(switcher.activeId(), 'default');
    assert.equal(activated.at(-1)!.id, 'default');
    assert.equal((await manager.remove('default')).ok, false);
    assert.equal((await manager.remove({ evil: true })).ok, false, 'renderer input is re-checked');
    assert.deepEqual(
      manager.view().profiles.map((p) => [p.id, p.active, p.isDefault]),
      [
        ['default', true, true],
        ['streaming-copy', false, false],
      ],
    );
  });

  it('exports a deck with embedded images and no local paths, and imports it back', async () => {
    const { manager, dir, loads } = setup();
    const profile = JSON.parse(readFileSync(join(dir, 'profile.json'), 'utf8'));
    profile.pages[0].keys[0].image = '/Users/someone/Pictures/secret-name.png';
    profile.pages[0].keys[1].image = 'app:Spotify';
    profile.pages[0].keys[2].image = '~/missing.png';
    profile.touchStrip = {
      items: [{ id: 'run', label: 'Run', image: 'icons/run.png', action: { type: 'shell', command: 'make' } }],
      apps: { Safari: [{ id: 'shot', label: 'Shot', image: '/Users/someone/Pictures/secret-name.png', action: { type: 'openApp', app: 'Screenshot' } }] },
    };
    writeFileSync(join(dir, 'profile.json'), JSON.stringify(profile));

    const exported = await manager.exportDeck('default');
    assert.ok(exported.ok, exported.ok ? '' : exported.message);
    assert.equal(exported.fileName, 'My-Deck.mobideck.json');
    assert.equal(exported.images, 1, 'identical pictures are stored once');
    assert.equal(exported.warnings.length, 1);
    assert.match(exported.warnings[0]!, /^pages\[0\]\.keys\[2\]\.image: image left out/);
    assert.doesNotMatch(exported.text, /someone|secret-name|icons\/run/, 'no local paths leave this computer');
    assert.ok(loads.includes('icons/run.png'));
    const deck = JSON.parse(exported.text);
    assert.equal(deck.format, 'mobideck-deck');
    assert.equal(deck.pages, undefined);
    assert.equal(deck.profile.pages[0].keys[0].image, `bundle:${pngHash}`);
    assert.equal(deck.profile.pages[0].keys[1].image, 'app:Spotify');
    assert.equal('image' in deck.profile.pages[0].keys[2], false);
    assert.equal(deck.profile.touchStrip.apps.Safari[0].image, `bundle:${pngHash}`);
    assert.equal(deck.activeProfile, undefined);
    assert.equal(deck.clipboardHistory, undefined);

    const preview = manager.previewImport(exported.text);
    assert.ok(preview.ok, preview.ok ? '' : preview.message);
    assert.equal(preview.preview.name, 'My Deck');
    assert.equal(preview.preview.images, 1);
    // The example's app keys (page 2) plus the two strip actions added above.
    assert.deepEqual(
      preview.preview.risky.filter((r) => r.path.startsWith('touchStrip')).map((r) => [r.kind, r.path, r.detail]),
      [
        ['shell', 'touchStrip.items[0].action', 'make'],
        ['openApp', 'touchStrip.apps["Safari"][0].action', 'Screenshot'],
      ],
    );
    assert.ok(preview.preview.risky.some((r) => r.path === 'pages[1].keys[0].action.mac' && r.kind === 'openApp'));
    assert.ok(!existsSync(join(dir, 'images')), 'a preview writes nothing');

    const refused = manager.commitImport(preview.preview.token, false);
    assert.equal(refused.ok, false, 'risky actions need explicit confirmation');
    const imported = manager.commitImport(preview.preview.token, true);
    assert.ok(imported.ok, imported.ok ? '' : imported.message);
    assert.equal(imported.id, 'my-deck');
    assert.equal(manager.view().active, 'default', 'an import never switches decks');
    const imagePath = join(dir, 'images', `${pngHash}.png`);
    assert.deepEqual(readFileSync(imagePath), png);
    if (process.platform !== 'win32') assert.equal(statSync(imagePath).mode & 0o777, 0o600);
    const saved = JSON.parse(readFileSync(join(dir, 'profiles', 'my-deck.json'), 'utf8'));
    assert.equal(saved.pages[0].keys[0].image, `images/${pngHash}.png`);
    assert.equal(manager.commitImport(preview.preview.token, true).ok, false, 'tokens are single-use');
  });

  it('import tokens expire and must come from a preview', () => {
    const { manager, tick } = setup();
    assert.equal(manager.commitImport('made-up', true).ok, false);
    const deck = { format: 'mobideck-deck', version: 1, profile: { name: 'Tiny', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [] }] }, images: {} };
    const preview = manager.previewImport(JSON.stringify(deck));
    assert.ok(preview.ok);
    assert.equal(preview.preview.risky.length, 0);
    tick(IMPORT_TOKEN_TTL_MS + 1);
    assert.equal(manager.commitImport(preview.preview.token, false).ok, false);
  });

  it('rejects malformed, oversized and tampered deck files', () => {
    const { manager } = setup();
    assert.equal(manager.previewImport('not json').ok, false);
    assert.equal(manager.previewImport('x'.repeat(8 * 1024 * 1024 + 1)).ok, false);
    const tampered = {
      format: 'mobideck-deck',
      version: 1,
      profile: { name: 'T', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [{ id: 'k', slot: 0, label: 'K', image: `bundle:${pngHash}`, action: { type: 'text', text: 'x' } }] }] },
      images: { [pngHash]: encodeRgbaPng(4, 4, new Uint8Array(64).fill(8)).toString('base64') },
    };
    const result = previewImport(JSON.stringify(tampered));
    assert.ok(!result.ok);
    assert.match(result.message, /do not match their hash/);
  });

  it('exportDeck output always passes the import validator', async () => {
    const profile = JSON.parse(readFileSync(EXAMPLE, 'utf8'));
    const result = await exportDeck(profile, { loadImage: async () => png, now: () => new Date('2026-12-01T10:00:00Z') });
    assert.ok(result.ok);
    const parsed = parseDeckBundle(result.text);
    assert.ok(parsed.ok);
    assert.equal(JSON.parse(result.text).exportedAt, '2026-12-01T10:00:00.000Z');
    assert.equal(deckFileName('Ünï  Stream / Deck!'), 'Uni-Stream-Deck.mobideck.json');
    assert.equal(deckFileName('???'), 'deck.mobideck.json');
  });
});
