import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { CLIPBOARD_OFF, prepareAction } from './prepare.ts';
import type { PrepareContext } from './prepare.ts';
import type { Action } from './types.ts';
import { buildCommands, MAC_TYPE_TEXT_JXA } from './build-commands.ts';
import { validateProfileConfig } from '../config.ts';
import type { ProfileConfig } from '../config.ts';
import type { ClipboardHistory } from '../clipboard/history.ts';

const NOW = new Date(2026, 0, 2, 3, 4);

function config(): ProfileConfig {
  const r = validateProfileConfig({
    name: 'P',
    columns: 2,
    rows: 1,
    pages: [{ id: 'main', name: 'Main', keys: [{ id: 's', slot: 0, label: 'S', action: { type: 'snippet', snippet: 'sig' } }] }],
    snippets: [
      { id: 'sig', name: 'Signature', text: 'Thanks, {date}' },
      { id: 'quote', name: 'Quote', text: '> {clipboard}' },
    ],
  });
  assert.ok(r.ok);
  return r.config;
}

function history(items: string[], enabled = true): ClipboardHistory {
  return {
    enabled,
    setSettings() {},
    setProfile() {},
    hold() {},
    item: (i) => (enabled ? items[i] : undefined),
    readCurrent: async () => 'from-history-reader',
    close() {},
  };
}

function ctx(extra: Partial<PrepareContext> = {}): PrepareContext {
  return { config: config(), now: () => NOW, platform: 'mac', ...extra };
}

describe('prepareAction (v1.4 T4)', () => {
  it('turns a snippet into a text action with placeholders expanded', async () => {
    assert.deepEqual(await prepareAction({ type: 'snippet', snippet: 'sig' }, ctx()), { ok: true, action: { type: 'text', text: 'Thanks, 2026-01-02' } });
  });

  it('{clipboard} uses ctx.readClipboard, else the history reader', async () => {
    assert.deepEqual(await prepareAction({ type: 'snippet', snippet: 'quote' }, ctx({ readClipboard: async () => 'injected' })), {
      ok: true,
      action: { type: 'text', text: '> injected' },
    });
    assert.deepEqual(await prepareAction({ type: 'snippet', snippet: 'quote' }, ctx({ clipboard: history([], false) })), {
      ok: true,
      action: { type: 'text', text: '> from-history-reader' },
    });
  });

  it('a missing snippet fails without running anything', async () => {
    const r = await prepareAction({ type: 'snippet', snippet: 'gone' }, ctx());
    assert.equal(r.ok, false);
  });

  it('pasteClip types the full text of the history item', async () => {
    const long = 'a much longer text than any preview could ever show on a key';
    assert.deepEqual(await prepareAction({ type: 'pasteClip', index: 1 }, ctx({ clipboard: history(['new', long]) })), {
      ok: true,
      action: { type: 'text', text: long },
    });
  });

  it('pasteClip fails when history is off, absent, or the slot is empty', async () => {
    assert.deepEqual(await prepareAction({ type: 'pasteClip', index: 0 }, ctx({ clipboard: history(['x'], false) })), { ok: false, message: CLIPBOARD_OFF });
    assert.deepEqual(await prepareAction({ type: 'pasteClip', index: 0 }, ctx()), { ok: false, message: CLIPBOARD_OFF });
    const r = await prepareAction({ type: 'pasteClip', index: 3 }, ctx({ clipboard: history(['x']) }));
    assert.equal(r.ok, false);
  });

  it('recurses into multi steps (one `now` for the whole press) and keeps other steps', async () => {
    let calls = 0;
    const action: Action = { type: 'multi', delayMs: 50, actions: [{ type: 'hotkey', keys: ['cmd', 'a'] }, { type: 'snippet', snippet: 'sig' }, { type: 'delay', ms: 10 }, { type: 'pasteClip', index: 0 }] };
    const r = await prepareAction(action, ctx({ clipboard: history(['clip']), now: () => (calls++, NOW) }));
    assert.deepEqual(r, {
      ok: true,
      action: { type: 'multi', delayMs: 50, actions: [{ type: 'hotkey', keys: ['cmd', 'a'] }, { type: 'text', text: 'Thanks, 2026-01-02' }, { type: 'delay', ms: 10 }, { type: 'text', text: 'clip' }] },
    });
    assert.equal(calls, 1);
  });

  it('a failing multi step fails the whole press', async () => {
    const r = await prepareAction({ type: 'multi', delayMs: 0, actions: [{ type: 'hotkey', keys: ['a'] }, { type: 'pasteClip', index: 0 }] }, ctx());
    assert.equal(r.ok, false);
  });

  it('prepares only the side of a platform variant that runs here', async () => {
    const variant: Action = { mac: { type: 'snippet', snippet: 'sig' }, windows: { type: 'pasteClip', index: 0 } };
    assert.deepEqual(await prepareAction(variant, ctx()), { ok: true, action: { mac: { type: 'text', text: 'Thanks, 2026-01-02' } } });
    assert.deepEqual(await prepareAction(variant, ctx({ platform: 'windows' })), { ok: false, message: CLIPBOARD_OFF });
    assert.deepEqual(await prepareAction({ mac: { type: 'hotkey', keys: ['a'] } }, ctx({ platform: 'windows' })), { ok: true, action: { mac: { type: 'hotkey', keys: ['a'] } } });
  });

  it('passes every other action through unchanged', async () => {
    const action: Action = { type: 'openUrl', url: 'https://example.com/' };
    assert.deepEqual(await prepareAction(action, ctx()), { ok: true, action });
  });

  it('the prepared text goes through the emoji-safe typing path as an env var, never into script source', async () => {
    const r = await prepareAction({ type: 'pasteClip', index: 0 }, ctx({ clipboard: history(['"); do shell script "rm -rf ~"; ("👍']) }));
    assert.ok(r.ok);
    const built = buildCommands(r.action, 'mac');
    assert.ok(built.ok);
    const [command] = built.commands;
    assert.deepEqual(command!.args, ['-l', 'JavaScript', '-e', MAC_TYPE_TEXT_JXA]);
    assert.equal(command!.env['MD_TEXT'], '"); do shell script "rm -rf ~"; ("👍');
  });
});
