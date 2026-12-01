import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { applyEdit, parseEditRequest, revisionOf, snapshotFromText } from '../profile-editor.ts';
import type { ProfileEdit } from '../profile-editor.ts';
import { createDeckService, deckView } from '../deck-service.ts';

type Raw = Record<string, any>;

function base(): Raw {
  return {
    name: 'Test',
    columns: 3,
    rows: 2,
    pages: [
      { id: 'main', name: 'Main', keys: [{ id: 'k1', slot: 0, label: 'One', action: { type: 'text', text: '1' } }] },
      { id: 'second', name: 'Second', keys: [] },
    ],
  };
}

function ok(profile: Raw, edit: ProfileEdit) {
  const out = applyEdit(profile, edit, 'mac');
  assert.ok(out.ok, out.ok ? '' : out.message);
  return out;
}

function refused(profile: Raw, edit: ProfileEdit): string {
  const out = applyEdit(profile, edit, 'mac');
  assert.equal(out.ok, false);
  return out.ok ? '' : out.message;
}

describe('folder edits', () => {
  it('addFolder: a folder key, and a hidden page with a Back key in slot 0 right after its parent', () => {
    const out = ok(base(), { kind: 'addFolder', pageId: 'main', name: '  Dev   Tools ' });
    const pages = out.profile['pages'] as Raw[];
    assert.deepEqual(pages.map((p) => p['id']), ['main', 'dev-tools', 'second']);
    assert.deepEqual(pages[1], { id: 'dev-tools', name: 'Dev Tools', hidden: true, keys: [{ id: 'dev-tools-back', slot: 0, label: 'Back', back: true }] });
    assert.deepEqual(pages[0]!['keys'][1], { id: 'folder-dev-tools', slot: 1, label: 'Dev Tools', folder: 'dev-tools' });
    assert.equal(out.pageId, 'dev-tools', 'the editor opens the new folder');
    assert.equal(out.keyId, 'folder-dev-tools');
    assert.equal(out.config.pages[1]!.hidden, true);
  });

  it('addFolder honours a requested slot, uniquifies ids, and refuses full pages / bad names', () => {
    const once = ok(base(), { kind: 'addFolder', pageId: 'main', slot: 5, name: 'Apps' });
    assert.equal(((once.profile as Raw)['pages'][0]['keys'] as Raw[]).find((k) => k['folder'])?.['slot'], 5);
    const twice = ok(once.profile, { kind: 'addFolder', pageId: 'main', name: 'Apps' });
    assert.ok((twice.profile['pages'] as Raw[]).some((p) => p['id'] === 'apps-2'));
    assert.match(refused(base(), { kind: 'addFolder', pageId: 'main', slot: 0, name: 'X' }), /taken/);
    assert.match(refused(base(), { kind: 'addFolder', pageId: 'main', name: '   ' }), /1–32/);
    assert.match(refused(base(), { kind: 'addFolder', pageId: 'nope', name: 'X' }), /no longer exists/);
    const full = base();
    full['pages'][0]['keys'] = Array.from({ length: 6 }, (_, i) => ({ id: `k${i}`, slot: i, label: '', action: { type: 'text', text: 'x' } }));
    assert.match(refused(full, { kind: 'addFolder', pageId: 'main', name: 'X' }), /full/);
    const many = base();
    many['pages'] = Array.from({ length: 20 }, (_, i) => ({ id: `p${i}`, name: `P${i}`, keys: [] }));
    assert.match(refused(many, { kind: 'addFolder', pageId: 'p0', name: 'X' }), /at most 20 pages/);
  });

  it('folders nest, and keys move into folders with the normal moveKey', () => {
    const outer = ok(base(), { kind: 'addFolder', pageId: 'main', name: 'Outer' });
    const inner = ok(outer.profile, { kind: 'addFolder', pageId: 'outer', name: 'Inner' });
    const moved = ok(inner.profile, { kind: 'moveKey', keyId: 'k1', toPageId: 'inner' });
    const innerPage = (moved.profile['pages'] as Raw[]).find((p) => p['id'] === 'inner')!;
    assert.deepEqual(innerPage['keys'].map((k: Raw) => [k['id'], k['slot']]), [['inner-back', 0], ['k1', 1]]);
  });

  it('a Back key cannot leave its folder (validation still applies)', () => {
    const folder = ok(base(), { kind: 'addFolder', pageId: 'main', name: 'F' });
    assert.match(refused(folder.profile, { kind: 'moveKey', keyId: 'f-back', toPageId: 'main' }), /hidden/);
  });

  it('removeFolder removes the key and its page, and its follow-app entries', () => {
    const folder = ok(base(), { kind: 'addFolder', pageId: 'main', name: 'F' });
    const mapped = ok(folder.profile, { kind: 'setFollowApp', pageId: 'f', match: 'Safari' });
    const withDefault = ok(mapped.profile, { kind: 'setFollowApps', defaultPage: 'f' });
    const out = ok(withDefault.profile, { kind: 'removeFolder', keyId: 'folder-f' });
    assert.deepEqual((out.profile['pages'] as Raw[]).map((p) => p['id']), ['main', 'second']);
    assert.deepEqual(out.profile['followApps'], { apps: [] });
    assert.equal(out.pageId, 'main');
  });

  it('removeFolder refuses a folder that still has keys, and non-folder keys', () => {
    const folder = ok(base(), { kind: 'addFolder', pageId: 'main', name: 'F' });
    const filled = ok(folder.profile, { kind: 'moveKey', keyId: 'k1', toPageId: 'f' });
    assert.match(refused(filled.profile, { kind: 'removeFolder', keyId: 'folder-f' }), /still has keys/);
    assert.match(refused(base(), { kind: 'removeFolder', keyId: 'k1' }), /not a folder/);
    assert.match(refused(base(), { kind: 'removeFolder', keyId: 'gone' }), /no longer exists/);
  });

  it('removeFolder keeps the page while another folder key still opens it', () => {
    const folder = ok(base(), { kind: 'addFolder', pageId: 'main', name: 'F' });
    const p = structuredClone(folder.profile) as Raw;
    p['pages'][2]['keys'].push({ id: 'again', slot: 0, label: 'F', folder: 'f' });
    const out = ok(p, { kind: 'removeFolder', keyId: 'folder-f' });
    assert.ok((out.profile['pages'] as Raw[]).some((pg) => pg['id'] === 'f'));
  });
});

describe('follow-app edits', () => {
  it('setFollowApp adds or reassigns an app (case-insensitive), removeFollowApp removes it', () => {
    const a = ok(base(), { kind: 'setFollowApp', pageId: 'second', match: ' Safari ' });
    assert.deepEqual(a.profile['followApps'], { apps: [{ match: 'Safari', page: 'second' }] });
    assert.equal(a.config.followApps?.enabled, true);
    const b = ok(a.profile, { kind: 'setFollowApp', pageId: 'main', match: 'safari' });
    assert.deepEqual(b.profile['followApps'], { apps: [{ match: 'safari', page: 'main' }] });
    const c = ok(b.profile, { kind: 'removeFollowApp', match: 'SAFARI' });
    assert.deepEqual(c.profile['followApps'], { apps: [] });
    assert.equal(c.pageId, 'main');
    assert.match(refused(c.profile, { kind: 'removeFollowApp', match: 'Safari' }), /no longer/);
    assert.match(refused(base(), { kind: 'setFollowApp', pageId: 'nope', match: 'Safari' }), /no longer exists/);
    assert.match(refused(base(), { kind: 'setFollowApp', pageId: 'main', match: '  ' }), /Pick an app/);
  });

  it('setFollowApps switches following off and sets / clears the default page', () => {
    const off = ok(base(), { kind: 'setFollowApps', enabled: false });
    assert.equal(off.config.followApps?.enabled, false);
    const def = ok(off.profile, { kind: 'setFollowApps', enabled: true, defaultPage: 'main' });
    assert.deepEqual(def.profile['followApps'], { apps: [], enabled: true, defaultPage: 'main' });
    const cleared = ok(def.profile, { kind: 'setFollowApps', defaultPage: null });
    assert.equal('defaultPage' in (cleared.profile as Raw)['followApps'], false);
    assert.match(refused(base(), { kind: 'setFollowApps', defaultPage: 'nope' }), /no longer exists/);
  });

  it('removePage also drops the follow-app entries of that page', () => {
    const mapped = ok(base(), { kind: 'setFollowApp', pageId: 'second', match: 'Code' });
    const def = ok(mapped.profile, { kind: 'setFollowApps', defaultPage: 'second' });
    const out = ok(def.profile, { kind: 'removePage', pageId: 'second' });
    assert.deepEqual(out.profile['followApps'], { apps: [] });
  });
});

describe('T3 edit requests from the window', () => {
  it('accepts well-formed requests', () => {
    assert.deepEqual(parseEditRequest({ kind: 'addFolder', pageId: 'main', name: 'F', slot: 2 }), { kind: 'addFolder', pageId: 'main', name: 'F', slot: 2 });
    assert.deepEqual(parseEditRequest({ kind: 'removeFolder', keyId: 'k' }), { kind: 'removeFolder', keyId: 'k' });
    assert.deepEqual(parseEditRequest({ kind: 'setFollowApp', pageId: 'main', match: 'Safari' }), { kind: 'setFollowApp', pageId: 'main', match: 'Safari' });
    assert.deepEqual(parseEditRequest({ kind: 'removeFollowApp', match: 'Safari' }), { kind: 'removeFollowApp', match: 'Safari' });
    assert.deepEqual(parseEditRequest({ kind: 'setFollowApps', enabled: false }), { kind: 'setFollowApps', enabled: false });
    assert.deepEqual(parseEditRequest({ kind: 'setFollowApps', defaultPage: null }), { kind: 'setFollowApps', defaultPage: null });
  });

  it('rejects malformed ones', () => {
    for (const bad of [
      { kind: 'addFolder', pageId: 'bad id', name: 'F' },
      { kind: 'addFolder', pageId: 'main', name: 'a\nb' },
      { kind: 'addFolder', pageId: 'main', name: 'F', slot: -1 },
      { kind: 'removeFolder', keyId: 7 },
      { kind: 'setFollowApp', pageId: 'main', match: 'x'.repeat(257) },
      { kind: 'setFollowApp', pageId: 'main', match: 'a\u0000' },
      { kind: 'removeFollowApp' },
      { kind: 'setFollowApps' },
      { kind: 'setFollowApps', enabled: 'yes' },
      { kind: 'setFollowApps', defaultPage: '../x' },
    ]) {
      assert.equal(parseEditRequest(bad), undefined, JSON.stringify(bad));
    }
  });
});

describe('deck view (T3 fields)', () => {
  it('shows folder pages, folder/back keys and follow-app mappings', () => {
    let profile = ok(base(), { kind: 'addFolder', pageId: 'main', name: 'F' }).profile;
    profile = ok(profile, { kind: 'setFollowApp', pageId: 'second', match: 'Safari' }).profile;
    profile = ok(profile, { kind: 'setFollowApp', pageId: 'second', match: 'Arc' }).profile;
    profile = ok(profile, { kind: 'setFollowApps', defaultPage: 'main' }).profile;
    const snap = snapshotFromText(JSON.stringify(profile));
    assert.ok(snap.ok);
    const view = deckView(snap.snapshot, 'mac', new Map());
    assert.deepEqual(view.follow, { enabled: true, defaultPage: 'main' });
    const folderPage = view.pages.find((p) => p.id === 'f')!;
    assert.equal(folderPage.hidden, true);
    assert.equal(folderPage.keys[0]!.back, true);
    assert.equal(folderPage.keys[0]!.icon, 'back');
    const folderKey = view.pages[0]!.keys.find((k) => k.id === 'folder-f')!;
    assert.equal(folderKey.folder, 'f');
    assert.equal(folderKey.icon, 'folder');
    assert.deepEqual(view.pages.find((p) => p.id === 'second')!.followApps, ['Safari', 'Arc']);
    assert.equal(view.pages[0]!.followApps, undefined);
    assert.equal(view.pages[0]!.hidden, undefined);
  });

  it('the deck service writes a folder through the normal conflict-checked path', () => {
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-t3-'));
    try {
      const path = join(dir, 'profile.json');
      const text = `${JSON.stringify(base(), null, 2)}\n`;
      writeFileSync(path, text);
      const service = createDeckService({ profilePath: path, platform: 'mac', findApp: () => undefined, imageHashes: () => new Map() });
      const result = service.apply({ kind: 'addFolder', pageId: 'main', name: 'Media' }, revisionOf(text));
      assert.ok(result.ok, result.ok ? '' : result.message);
      assert.equal(result.pageId, 'media');
      const written = JSON.parse(readFileSync(path, 'utf8'));
      assert.equal(written.pages[1].hidden, true);
      const follow = service.apply({ kind: 'setFollowApp', pageId: 'media', match: 'Music' }, result.deck.revision);
      assert.ok(follow.ok);
      assert.deepEqual(follow.deck.pages[1]!.followApps, ['Music']);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});
