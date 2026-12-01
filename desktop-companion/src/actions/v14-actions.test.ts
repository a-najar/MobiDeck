import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { buildCommands, NOT_IMPLEMENTED } from './build-commands.ts';
import { validateAction } from './validate.ts';
import type { ValidationError } from './validate.ts';
import type { Action } from './types.ts';
import { prepareAction } from './prepare.ts';
import { validateProfileConfig } from '../config.ts';

describe('v1.4 delay steps in multi', () => {
  it('add to the pause before the next real step; a trailing delay is dropped', () => {
    const action: Action = {
      type: 'multi',
      delayMs: 100,
      actions: [{ type: 'delay', ms: 50 }, { type: 'text', text: 'a' }, { type: 'delay', ms: 300 }, { type: 'delay', ms: 200 }, { type: 'text', text: 'b' }, { type: 'text', text: 'c' }, { type: 'delay', ms: 999 }],
    };
    const built = buildCommands(action, 'mac');
    assert.ok(built.ok);
    assert.deepEqual(
      built.commands.map((c) => [c.env['MD_TEXT'], c.delayBeforeMs ?? 0]),
      [
        ['a', 50],
        ['b', 600],
        ['c', 100],
      ],
    );
  });

  it('without delay steps behaves exactly as before', () => {
    const built = buildCommands({ type: 'multi', delayMs: 100, actions: [{ type: 'text', text: 'a' }, { type: 'text', text: 'b' }] }, 'windows');
    assert.ok(built.ok);
    assert.deepEqual(built.commands.map((c) => c.delayBeforeMs), [undefined, 100]);
  });
});

describe('v1.4 action contracts not implemented yet', () => {
  it('meeting / snippet / pasteClip answer "not implemented" instead of running anything', () => {
    for (const action of [{ type: 'meeting', command: 'leave' }, { type: 'snippet', snippet: 's' }, { type: 'pasteClip', index: 0 }] as Action[]) {
      assert.deepEqual(buildCommands(action, 'mac'), { ok: false, message: NOT_IMPLEMENTED });
    }
  });

  it('prepareAction passes actions through until track T4 lands', async () => {
    const r = validateProfileConfig({ name: 'P', columns: 1, rows: 1, pages: [{ id: 'm', name: 'M', keys: [] }] });
    assert.ok(r.ok);
    const action: Action = { type: 'text', text: 'x' };
    assert.deepEqual(await prepareAction(action, { config: r.config, now: () => new Date(0) }), { ok: true, action });
  });

  it('validateAction normalises the new types', () => {
    const errors: ValidationError[] = [];
    assert.deepEqual(validateAction({ type: 'meeting', command: 'toggleMute' }, 'a', errors), { type: 'meeting', command: 'toggleMute' });
    assert.deepEqual(validateAction({ type: 'pasteClip', index: 19 }, 'a', errors), { type: 'pasteClip', index: 19 });
    assert.deepEqual(validateAction({ type: 'snippet', snippet: 'sig' }, 'a', errors), { type: 'snippet', snippet: 'sig' });
    assert.deepEqual(errors, []);
  });
});
