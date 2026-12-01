import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DEFAULT_PROFILE_ID, MAX_PROFILES, checkProfileName, createProfileStore, isProfileId, slugify } from './store.ts';

const EXAMPLE = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'examples', 'profile.example.json');
const dirs: string[] = [];
afterEach(() => {
  for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
});

/** A temp MOBIDECK_HOME holding a COPY of the example profile (never the real ~/.mobideck). */
function home(): string {
  const dir = mkdtempSync(join(tmpdir(), 'mobideck-profiles-'));
  dirs.push(dir);
  copyFileSync(EXAMPLE, join(dir, 'profile.json'));
  return dir;
}

describe('profile store (v1.4 decks)', () => {
  it('migration: an existing profile.json becomes the default deck, untouched', () => {
    const dir = home();
    const before = readFileSync(join(dir, 'profile.json'), 'utf8');
    const store = createProfileStore(dir);
    const list = store.list();
    assert.equal(list.length, 1);
    assert.equal(list[0]!.id, DEFAULT_PROFILE_ID);
    assert.equal(list[0]!.name, 'My Deck');
    assert.equal(list[0]!.valid, true);
    assert.equal(store.pathFor('default'), join(dir, 'profile.json'));
    assert.equal(readFileSync(join(dir, 'profile.json'), 'utf8'), before);
    assert.equal(existsSync(join(dir, 'profiles')), false, 'nothing is created until a second deck exists');
  });

  it('creates, duplicates, renames and deletes decks next to profile.json, privately', () => {
    const dir = home();
    const store = createProfileStore(dir);
    const created = store.create('Streaming Setup', { columns: 4, rows: 2 });
    assert.ok(created.ok);
    assert.equal(created.value, 'streaming-setup');
    const path = join(dir, 'profiles', 'streaming-setup.json');
    assert.ok(existsSync(path));
    if (process.platform !== 'win32') {
      assert.equal(statSync(path).mode & 0o777, 0o600);
      assert.equal(statSync(join(dir, 'profiles')).mode & 0o777, 0o700);
    }
    const loaded = store.load('streaming-setup');
    assert.ok(loaded?.ok);
    assert.equal(loaded.config.columns, 4);

    const dup = store.duplicate('default', 'Streaming Setup');
    assert.ok(dup.ok);
    assert.equal(dup.value, 'streaming-setup-2', 'ids stay unique');
    const dupLoaded = store.load('streaming-setup-2');
    const original = store.load('default');
    assert.ok(dupLoaded?.ok && original?.ok);
    assert.deepEqual(dupLoaded.config.pages, original.config.pages, 'a duplicate copies every page and key');

    assert.ok(store.rename('streaming-setup-2', '  Coding  ').ok);
    assert.equal(store.list().find((e) => e.id === 'streaming-setup-2')!.name, 'Coding');
    assert.ok(store.rename('default', 'Main deck').ok);
    assert.equal(JSON.parse(readFileSync(join(dir, 'profile.json'), 'utf8')).name, 'Main deck');

    assert.deepEqual(
      store.list().map((e) => e.id),
      ['default', 'streaming-setup-2', 'streaming-setup'],
      'default first, then by name',
    );
    assert.ok(store.remove('streaming-setup').ok);
    assert.equal(store.has('streaming-setup'), false);
    assert.equal(store.remove('default').ok, false, 'profile.json is never deleted');
    assert.ok(existsSync(join(dir, 'profile.json')));
  });

  it('rejects bad names and never builds a path from a bad id', () => {
    const store = createProfileStore(home());
    assert.equal(store.create('').ok, false);
    assert.equal(store.create('x'.repeat(65)).ok, false);
    assert.equal(store.create('tab\there').ok, false);
    assert.equal(store.pathFor('../profile'), undefined);
    assert.equal(store.pathFor('..'), undefined);
    assert.equal(store.load('a/b'), undefined);
    assert.equal(store.rename('../../etc', 'x').ok, false);
    assert.equal(isProfileId('ok_id-1'), true);
    assert.equal(isProfileId('no.dots'), false);
  });

  it('lists an invalid deck file as invalid (so it is not offered to phones)', () => {
    const dir = home();
    mkdirSync(join(dir, 'profiles'));
    writeFileSync(join(dir, 'profiles', 'broken.json'), '{ "name": "Broken", "columns": 99 }');
    writeFileSync(join(dir, 'profiles', 'notes.txt'), 'ignored');
    const entry = createProfileStore(dir).list().find((e) => e.id === 'broken');
    assert.ok(entry);
    assert.equal(entry.valid, false);
    assert.equal(entry.name, 'Broken');
    assert.ok(entry.error);
  });

  it('caps the number of decks', () => {
    const store = createProfileStore(home());
    for (let i = 1; i < MAX_PROFILES; i++) assert.ok(store.create(`Deck ${i}`).ok, `deck ${i}`);
    assert.equal(store.create('One too many').ok, false);
    assert.equal(store.list().length, MAX_PROFILES);
  });

  it('slugs and names', () => {
    assert.equal(slugify('Ünïcødé Stream!'), 'unic-de-stream'); // accents dropped, other letters split
    assert.equal(slugify('default'), 'deck');
    assert.equal(slugify('!!!'), 'deck');
    assert.equal(slugify('a'.repeat(80)).length, 40);
    assert.deepEqual(checkProfileName('  Hi '), { ok: true, value: 'Hi' });
  });
});
