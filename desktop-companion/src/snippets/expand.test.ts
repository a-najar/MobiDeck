import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { expandSnippet, expandSnippetText, formatDate, formatTime, typableClipboardText } from './expand.ts';

// Local-time constructor: the same wall clock in every time zone the tests run in.
const NOW = new Date(2026, 2, 7, 9, 5, 42);

describe('snippet expansion (v1.4 T4)', () => {
  it('expands date, time and datetime in local time, zero-padded', async () => {
    assert.equal(formatDate(NOW), '2026-03-07');
    assert.equal(formatTime(NOW), '09:05');
    assert.deepEqual(await expandSnippetText('On {date} at {time} ({datetime})', { now: NOW }), {
      ok: true,
      text: 'On 2026-03-07 at 09:05 (2026-03-07 09:05)',
    });
  });

  it('keeps {{ and }} as literal braces and does not expand inside them', async () => {
    assert.deepEqual(await expandSnippetText('{{date}} is {date}; {{}}', { now: NOW }), { ok: true, text: '{date} is 2026-03-07; {}' });
  });

  it('reads the clipboard at most once per expansion', async () => {
    let reads = 0;
    const readClipboard = async (): Promise<string> => {
      reads++;
      return 'hello';
    };
    assert.deepEqual(await expandSnippetText('{clipboard} / {clipboard}', { now: NOW, readClipboard }), { ok: true, text: 'hello / hello' });
    assert.equal(reads, 1);
  });

  it('does not read the clipboard when the snippet has no {clipboard}', async () => {
    let reads = 0;
    await expandSnippetText('Hi {date}', { now: NOW, readClipboard: async () => (reads++, 'x') });
    assert.equal(reads, 0);
  });

  it('an empty or unreadable clipboard becomes empty text; a fully empty result fails', async () => {
    assert.deepEqual(await expandSnippetText('[{clipboard}]', { now: NOW, readClipboard: async () => undefined }), { ok: true, text: '[]' });
    assert.deepEqual(await expandSnippetText('[{clipboard}]', { now: NOW, readClipboard: async () => Promise.reject(new Error('busy')) }), { ok: true, text: '[]' });
    assert.deepEqual(await expandSnippetText('[{clipboard}]', { now: NOW }), { ok: true, text: '[]' });
    const empty = await expandSnippetText('{clipboard}', { now: NOW, readClipboard: async () => '' });
    assert.equal(empty.ok, false);
  });

  it('drops control characters from clipboard text (keeps newline and tab) and normalises CRLF', () => {
    assert.equal(typableClipboardText('a\r\nb\rc\td\u0007e\u001b[31m'), 'a\nb\nc\tde[31m');
    assert.equal(typableClipboardText(undefined), '');
    assert.equal(typableClipboardText('x'.repeat(5000)).length, 2000);
  });

  it('keeps emoji and other scripts intact (they are typed through the Unicode path)', async () => {
    assert.deepEqual(await expandSnippetText('👋🏽 مرحبا {clipboard}', { now: NOW, readClipboard: async () => '👨‍👩‍👧' }), { ok: true, text: '👋🏽 مرحبا 👨‍👩‍👧' });
  });

  it('fails on an invalid template and on a result over 2000 characters', async () => {
    assert.equal((await expandSnippetText('{nope}', { now: NOW })).ok, false);
    const long = await expandSnippetText(`${'x'.repeat(1990)}{clipboard}`, { now: NOW, readClipboard: async () => 'y'.repeat(20) });
    assert.equal(long.ok, false);
  });

  it('looks the snippet up by id', async () => {
    const snippets = [{ id: 'sig', name: 'Signature', text: 'Best, A ({date})' }];
    assert.deepEqual(await expandSnippet(snippets, 'sig', { now: NOW }), { ok: true, text: 'Best, A (2026-03-07)' });
    assert.equal((await expandSnippet(snippets, 'gone', { now: NOW })).ok, false);
    assert.equal((await expandSnippet(undefined, 'sig', { now: NOW })).ok, false);
  });
});
