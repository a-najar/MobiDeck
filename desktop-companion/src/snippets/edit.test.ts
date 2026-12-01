// v1.4 T4 editor edits: the snippet library and "Add clipboard page", through applyEdit (so every
// result is re-validated like any other edit) and the IPC request parser.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { applyEdit, parseEditRequest } from '../profile-editor.ts';
import type { ProfileEdit } from '../profile-editor.ts';
import { snippetUsage } from './edit.ts';
import { buildCatalogKey } from '../action-catalog.ts';

type Raw = Record<string, unknown>;

function base(extra: Raw = {}): Raw {
  return {
    name: 'P',
    columns: 3,
    rows: 2,
    pages: [{ id: 'main', name: 'Main', keys: [{ id: 'k', slot: 0, label: 'K', action: { type: 'text', text: 'x' } }] }],
    ...extra,
  };
}

function ok(profile: Raw, edit: ProfileEdit): Raw {
  const out = applyEdit(profile, edit, 'mac');
  assert.ok(out.ok, out.ok ? '' : out.message);
  return out.profile;
}

function refused(profile: Raw, edit: ProfileEdit): string {
  const out = applyEdit(profile, edit, 'mac');
  assert.equal(out.ok, false);
  return out.ok ? '' : out.message;
}

describe('snippet library edits (v1.4 T4)', () => {
  it('adds snippets with ids from their names (unique), normalising CRLF', () => {
    let p = ok(base(), { kind: 'setSnippet', name: ' Email  sign-off ', text: 'Best,\r\nAhmad {date}' });
    p = ok(p, { kind: 'setSnippet', name: 'Email sign-off', text: 'Again' });
    assert.deepEqual(p['snippets'], [
      { id: 'email-sign-off', name: 'Email sign-off', text: 'Best,\nAhmad {date}' },
      { id: 'email-sign-off-2', name: 'Email sign-off', text: 'Again' },
    ]);
  });

  it('changes an existing snippet in place and keeps unknown fields', () => {
    const p = ok(base({ snippets: [{ id: 's', name: 'Old', text: 'old', note: 'mine' }] }), { kind: 'setSnippet', id: 's', name: 'New', text: 'new {time}' });
    assert.deepEqual(p['snippets'], [{ id: 's', name: 'New', text: 'new {time}', note: 'mine' }]);
  });

  it('refuses bad names, empty or invalid text, unknown placeholders and unknown ids', () => {
    refused(base(), { kind: 'setSnippet', name: '  ', text: 'x' });
    refused(base(), { kind: 'setSnippet', name: 'x'.repeat(33), text: 'x' });
    refused(base(), { kind: 'setSnippet', name: 'A', text: '   ' });
    refused(base(), { kind: 'setSnippet', name: 'A', text: 'x'.repeat(2001) });
    refused(base(), { kind: 'setSnippet', name: 'A', text: 'bell\u0007' });
    assert.match(refused(base(), { kind: 'setSnippet', name: 'A', text: 'Hi {name}' }), /placeholder/);
    refused(base(), { kind: 'setSnippet', id: 'nope', name: 'A', text: 'x' });
  });

  it('removes an unused snippet; refuses one a key (or a multi step) still uses', () => {
    const used = base({ snippets: [{ id: 's', name: 'S', text: 'x' }, { id: 't', name: 'T', text: 'y' }] });
    (used['pages'] as Raw[])[0]!['keys'] = [
      { id: 'k', slot: 0, label: 'K', action: { type: 'multi', delayMs: 0, actions: [{ type: 'snippet', snippet: 's' }] } },
    ];
    assert.equal(snippetUsage(used, 's'), 1);
    assert.match(refused(used, { kind: 'removeSnippet', id: 's' }), /used by a key/);
    const p = ok(used, { kind: 'removeSnippet', id: 't' });
    assert.deepEqual(p['snippets'], [{ id: 's', name: 'S', text: 'x' }]);
    const last = ok(base({ snippets: [{ id: 't', name: 'T', text: 'y' }] }), { kind: 'removeSnippet', id: 't' });
    assert.equal('snippets' in last, false);
    refused(base(), { kind: 'removeSnippet', id: 'nope' });
  });

  it('a snippet key made from the catalogue validates only when the snippet exists', () => {
    const built = buildCatalogKey('snippet', { snippet: 'sig', label: 'Sig' }, { platform: 'mac', findPickedPath: () => undefined });
    assert.ok(built.ok);
    if (!built.ok) return;
    assert.deepEqual(built.key.action, { type: 'snippet', snippet: 'sig' });
    assert.equal(built.key.icon, 'snippet');
    refused(base(), { kind: 'addKey', pageId: 'main', key: built.key });
    const p = ok(base({ snippets: [{ id: 'sig', name: 'Sig', text: 'x' }] }), { kind: 'addKey', pageId: 'main', key: built.key });
    assert.equal(((p['pages'] as Raw[])[0]!['keys'] as Raw[]).length, 2);
    const noChoice = buildCatalogKey('snippet', {}, { platform: 'mac', findPickedPath: () => undefined });
    assert.equal(noChoice.ok, false);
  });

  it('paste-clip entries take a 1-based item number', () => {
    const ctx = { platform: 'windows' as const, findPickedPath: () => undefined };
    const first = buildCatalogKey('paste-clip', {}, ctx);
    assert.ok(first.ok && first.key.label === 'Clip 1');
    assert.deepEqual(first.ok && first.key.action, { type: 'pasteClip', index: 0 });
    const third = buildCatalogKey('paste-clip', { clip: '3' }, ctx);
    assert.deepEqual(third.ok && third.key.action, { type: 'pasteClip', index: 2 });
    for (const clip of ['0', '21', 'x', '-1', '01']) assert.equal(buildCatalogKey('paste-clip', { clip }, ctx).ok, false, clip);
  });
});

describe('add clipboard page (v1.4 T4)', () => {
  it('adds a page of pasteClip keys, as many as fit (default 8)', () => {
    const out = applyEdit(base(), { kind: 'addClipboardPage' }, 'mac');
    assert.ok(out.ok);
    if (!out.ok) return;
    assert.equal(out.pageId, 'clipboard');
    const page = (out.profile['pages'] as Raw[])[1]!;
    assert.equal(page['name'], 'Clipboard');
    const keys = page['keys'] as Raw[];
    assert.equal(keys.length, 6); // 3 × 2 grid
    assert.deepEqual(keys[0], { id: 'clip-1', slot: 0, label: 'Clip 1', icon: 'clipboard', action: { type: 'pasteClip', index: 0 } });
    assert.deepEqual(keys[5]!['action'], { type: 'pasteClip', index: 5 });
  });

  it('a second clipboard page gets a unique name and ids', () => {
    const once = ok(base(), { kind: 'addClipboardPage', count: 2 });
    const twice = ok(once, { kind: 'addClipboardPage', count: 2 });
    const page = (twice['pages'] as Raw[])[2]!;
    assert.equal(page['name'], 'Clipboard 2');
    assert.equal(page['id'], 'clipboard-2');
    assert.deepEqual((page['keys'] as Raw[]).map((k) => k['id']), ['clip-1-2', 'clip-2-2']);
  });

  it('refuses a bad count', () => {
    refused(base(), { kind: 'addClipboardPage', count: 0 });
    refused(base(), { kind: 'addClipboardPage', count: 21 });
  });
});

describe('IPC parsing of T4 edits', () => {
  it('accepts well-formed requests', () => {
    assert.deepEqual(parseEditRequest({ kind: 'setSnippet', name: 'A', text: 'line\r\nline\ttab' }), { kind: 'setSnippet', name: 'A', text: 'line\r\nline\ttab' });
    assert.deepEqual(parseEditRequest({ kind: 'setSnippet', id: 'a', name: 'A', text: 'x' }), { kind: 'setSnippet', id: 'a', name: 'A', text: 'x' });
    assert.deepEqual(parseEditRequest({ kind: 'removeSnippet', id: 'a' }), { kind: 'removeSnippet', id: 'a' });
    assert.deepEqual(parseEditRequest({ kind: 'addClipboardPage' }), { kind: 'addClipboardPage' });
    assert.deepEqual(parseEditRequest({ kind: 'addClipboardPage', count: 4 }), { kind: 'addClipboardPage', count: 4 });
  });

  it('rejects malformed ones', () => {
    for (const bad of [
      { kind: 'setSnippet', name: 'A' },
      { kind: 'setSnippet', name: 'A', text: 5 },
      { kind: 'setSnippet', name: 'A\n', text: 'x' },
      { kind: 'setSnippet', id: 'bad id', name: 'A', text: 'x' },
      { kind: 'setSnippet', name: 'A', text: 'esc\u001b' },
      { kind: 'setSnippet', name: 'A', text: 'x'.repeat(2001) },
      { kind: 'removeSnippet' },
      { kind: 'removeSnippet', id: '../x' },
      { kind: 'addClipboardPage', count: 1.5 },
      { kind: 'addClipboardPage', count: '4' },
      { kind: 'addClipboardPage', count: 99 },
    ]) {
      assert.equal(parseEditRequest(bad), undefined, JSON.stringify(bad));
    }
  });
});
