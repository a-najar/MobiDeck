import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { LIVE_SOURCES, TOGGLE_BUILTINS, validateLiveConfig, validateToggleConfig } from './config.ts';
import type { ValidationError } from '../actions/validate.ts';

describe('live / toggle config (v1.4)', () => {
  it('every live source and toggle builtin validates on its own', () => {
    for (const source of LIVE_SOURCES) {
      const errors: ValidationError[] = [];
      assert.deepEqual(validateLiveConfig({ source }, 'live', errors), { source });
      assert.deepEqual(errors, []);
    }
    for (const builtin of TOGGLE_BUILTINS) {
      const errors: ValidationError[] = [];
      assert.deepEqual(validateToggleConfig({ builtin }, 'toggle', errors), { builtin });
      assert.deepEqual(errors, []);
    }
  });

  it('rejects non-objects and options of other sources', () => {
    for (const [value, path] of [
      ['cpu', 'live'],
      [{ source: 'battery', seconds: true }, 'live.seconds'],
      [{ source: 'clock', seconds: 'yes' }, 'live.seconds'],
      [{ source: 'nowPlaying', artwork: 1 }, 'live.artwork'],
      [{ source: 'unreadMail', app: '' }, 'live.app'],
      [{ source: 'cpu', intervalMs: 1.5 }, 'live.intervalMs'],
    ] as const) {
      const errors: ValidationError[] = [];
      assert.equal(validateLiveConfig(value, 'live', errors), undefined, JSON.stringify(value));
      assert.ok(errors.some((e) => e.path === path), `${JSON.stringify(errors)} should include ${path}`);
    }
  });

  it('toggle look fields are validated', () => {
    const errors: ValidationError[] = [];
    assert.deepEqual(validateToggleConfig({ builtin: 'mute', onLabel: 'Muted', onIcon: 'mute' }, 't', errors), { builtin: 'mute', onLabel: 'Muted', onIcon: 'mute' });
    assert.equal(validateToggleConfig({ builtin: 'mute', onLabel: 'x'.repeat(25) }, 't', errors), undefined);
    assert.equal(validateToggleConfig('mute', 't', errors), undefined);
  });
});
