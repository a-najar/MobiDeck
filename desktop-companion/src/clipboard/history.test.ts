// Clipboard history (v1.4 T4) against a FAKE clipboard and manual timers. Nothing here reads the
// real clipboard.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { addToHistory, clipPreview, createClipboardHistory, isKeepableText, pasteClipKeys } from './history.ts';
import type { ClipboardHistory } from './history.ts';
import { createKeyStateHub } from '../keystate/hub.ts';
import type { KeyStateHub } from '../keystate/hub.ts';
import { validateProfileConfig } from '../config.ts';
import type { ProfileConfig } from '../config.ts';
import { FakeClipboard, manualTimers, settle } from '../testing/clipboard-fakes.ts';

function profile(keys: Array<Record<string, unknown>>): ProfileConfig {
  const r = validateProfileConfig({ name: 'P', columns: 4, rows: 1, pages: [{ id: 'main', name: 'Main', keys }] });
  assert.ok(r.ok, JSON.stringify(r));
  return r.config;
}

const clipKeys = profile([
  { id: 'c0', slot: 0, label: 'Clip 1', action: { type: 'pasteClip', index: 0 } },
  { id: 'c1', slot: 1, label: 'Clip 2', action: { type: 'pasteClip', index: 1 } },
  { id: 'other', slot: 2, label: 'Other', action: { type: 'text', text: 'x' } },
]);

function setup(options: { enabled?: boolean; maxItems?: number; withChangeCount?: boolean } = {}) {
  const clip = new FakeClipboard({ withChangeCount: options.withChangeCount ?? true });
  const timers = manualTimers();
  const hub: KeyStateHub = createKeyStateHub({ minIntervalMs: 0 });
  const history: ClipboardHistory = createClipboardHistory({
    hub,
    reader: clip,
    settings: { enabled: options.enabled ?? true, maxItems: options.maxItems ?? 8 },
    setTimer: timers.setTimer,
  });
  history.setProfile(clipKeys);
  return { clip, timers, hub, history };
}

describe('clipboard history helpers', () => {
  it('previews are one trimmed line of at most 24 chars, never splitting an emoji', () => {
    assert.equal(clipPreview('  hello\n  world  '), 'hello world');
    assert.equal(clipPreview('x'.repeat(24)), 'x'.repeat(24));
    const long = clipPreview('The quick brown fox jumps over the lazy dog');
    assert.equal(long, 'The quick brown fox jum…');
    assert.ok(long.length <= 24);
    const emoji = clipPreview(`${'a'.repeat(22)}👍🏽👍🏽`);
    assert.ok(emoji.length <= 24);
    assert.ok(!/[\ud800-\udbff]…$/.test(emoji));
  });

  it('keeps non-blank text of at most 2000 chars', () => {
    assert.equal(isKeepableText('a'), true);
    assert.equal(isKeepableText('   \n'), false);
    assert.equal(isKeepableText(undefined), false);
    assert.equal(isKeepableText('a'.repeat(2001)), false);
  });

  it('adds newest first, moves a re-copied item to the front, and caps', () => {
    assert.deepEqual(addToHistory(['b', 'a'], 'c', 3), ['c', 'b', 'a']);
    assert.deepEqual(addToHistory(['b', 'a'], 'a', 3), ['a', 'b']);
    assert.deepEqual(addToHistory(['c', 'b', 'a'], 'd', 3), ['d', 'c', 'b']);
  });

  it('finds the keys whose tap action is pasteClip', () => {
    assert.deepEqual([...pasteClipKeys(clipKeys)], [['c0', 0], ['c1', 1]]);
  });
});

describe('clipboard history service', () => {
  it('is off by default: never reads the clipboard and publishes nothing', async () => {
    const { clip, timers, hub, history } = setup({ enabled: false });
    clip.copy('secret');
    history.hold('phones', true);
    await timers.fire();
    assert.equal(clip.reads, 0);
    assert.equal(clip.polls.length, 0);
    assert.equal(timers.pending(), 0);
    assert.equal(history.item(0), undefined);
    assert.deepEqual(hub.snapshot(), []);
    assert.equal(history.enabled, false);
  });

  it('only polls while a phone is connected', async () => {
    const { clip, timers, history } = setup();
    clip.copy('a');
    await timers.fire();
    assert.equal(clip.polls.length, 0);
    history.hold('phones', true);
    await settle();
    assert.equal(clip.polls.length, 1);
    assert.equal(timers.pending(), 1);
    history.hold('phones', false);
    assert.equal(timers.pending(), 0);
    await timers.fire();
    assert.equal(clip.polls.length, 1);
  });

  it('records new copies newest first and publishes ≤ 24-char previews to pasteClip keys only', async () => {
    const { clip, timers, hub, history } = setup();
    clip.copy('first');
    history.hold('phones', true);
    await settle();
    clip.copy('The second copied text is quite a bit longer');
    await timers.fire();
    assert.equal(history.item(0), 'The second copied text is quite a bit longer');
    assert.equal(history.item(1), 'first');
    assert.deepEqual(hub.snapshot(), [
      { id: 'c0', label: 'The second copied text…' },
      { id: 'c1', label: 'first' },
    ]);
    for (const s of hub.snapshot()) assert.ok((s.label ?? '').length <= 24);
  });

  it('skips the text read when the change count did not move', async () => {
    const { clip, timers, history } = setup();
    clip.copy('a');
    history.hold('phones', true);
    await settle();
    const reads = clip.reads;
    await timers.fire();
    await timers.fire();
    assert.equal(clip.reads, reads);
    assert.deepEqual(clip.polls.slice(1), [1, 1]);
  });

  it('never keeps concealed (password manager) items', async () => {
    const { clip, timers, hub, history } = setup();
    history.hold('phones', true);
    await settle();
    clip.copy('hunter2', true);
    await timers.fire();
    assert.equal(history.item(0), undefined);
    assert.deepEqual(hub.snapshot(), []);
    clip.copy('fine');
    await timers.fire();
    assert.equal(history.item(0), 'fine');
    assert.equal(history.item(1), undefined);
  });

  it('works without a change count (Windows): compares by text', async () => {
    const { clip, timers, history } = setup({ withChangeCount: false });
    clip.copy('one');
    history.hold('phones', true);
    await settle();
    await timers.fire();
    assert.equal(history.item(0), 'one');
    assert.equal(history.item(1), undefined);
    clip.copy('two');
    await timers.fire();
    assert.equal(history.item(0), 'two');
    assert.equal(history.item(1), 'one');
  });

  it('caps at maxItems and de-duplicates', async () => {
    const { clip, timers, history } = setup({ maxItems: 2 });
    history.hold('phones', true);
    for (const t of ['a', 'b', 'c', 'b']) {
      clip.copy(t);
      await timers.fire();
    }
    assert.deepEqual([history.item(0), history.item(1), history.item(2)], ['b', 'c', undefined]);
  });

  it('ignores blank and over-long copies', async () => {
    const { clip, timers, history } = setup();
    history.hold('phones', true);
    clip.copy('   ');
    await timers.fire();
    clip.copy('x'.repeat(2001));
    await timers.fire();
    assert.equal(history.item(0), undefined);
  });

  it('survives a failed read and keeps polling', async () => {
    const { clip, timers, history } = setup();
    clip.failNext = true;
    history.hold('phones', true);
    await settle();
    assert.equal(timers.pending(), 1);
    clip.copy('after');
    await timers.fire();
    assert.equal(history.item(0), 'after');
  });

  it('turning it off forgets every item, clears the previews and stops polling', async () => {
    const { clip, timers, hub, history } = setup();
    clip.copy('a');
    history.hold('phones', true);
    await settle();
    assert.equal(hub.snapshot().length, 1);
    history.setSettings({ enabled: false, maxItems: 8 });
    assert.deepEqual(hub.snapshot(), []);
    assert.equal(history.item(0), undefined);
    assert.equal(timers.pending(), 0);
    // Back on: starts from an empty history (nothing survived in memory).
    history.setSettings({ enabled: true, maxItems: 8 });
    await settle();
    assert.equal(history.item(0), 'a');
    assert.equal(history.item(1), undefined);
  });

  it('lowering maxItems drops the oldest items', async () => {
    const { clip, timers, history } = setup();
    history.hold('phones', true);
    for (const t of ['a', 'b', 'c']) {
      clip.copy(t);
      await timers.fire();
    }
    history.setSettings({ enabled: true, maxItems: 1 });
    assert.equal(history.item(0), 'c');
    assert.equal(history.item(1), undefined);
  });

  it('follows profile changes: new pasteClip keys get previews, removed ones are cleared', async () => {
    const { clip, timers, hub, history } = setup();
    clip.copy('x');
    history.hold('phones', true);
    await settle();
    assert.deepEqual(hub.snapshot(), [{ id: 'c0', label: 'x' }]);
    history.setProfile(profile([{ id: 'n0', slot: 0, label: 'New', action: { type: 'pasteClip', index: 0 } }]));
    assert.deepEqual(hub.snapshot(), [{ id: 'n0', label: 'x' }]);
    await timers.fire();
  });

  it('close forgets everything and clears the previews', async () => {
    const { clip, hub, history, timers } = setup();
    clip.copy('x');
    history.hold('phones', true);
    await settle();
    history.close();
    assert.deepEqual(hub.snapshot(), []);
    assert.equal(history.item(0), undefined);
    assert.equal(history.enabled, false);
    assert.equal(timers.pending(), 0);
  });

  it('readCurrent reads the clipboard for {clipboard} even with history off', async () => {
    const { clip, history } = setup({ enabled: false });
    clip.copy('now');
    assert.equal(await history.readCurrent!(), 'now');
  });

  it('without a reader it stays empty', async () => {
    const hub = createKeyStateHub({ minIntervalMs: 0 });
    const history = createClipboardHistory({ hub, settings: { enabled: true, maxItems: 8 } });
    history.setProfile(clipKeys);
    history.hold('phones', true);
    assert.equal(history.item(0), undefined);
    assert.equal(await history.readCurrent!(), undefined);
    history.close();
  });
});
