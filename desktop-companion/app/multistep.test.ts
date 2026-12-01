import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { moved, summaryText, totalPauseMs } from './renderer/multistep.ts';

describe('multi-step editor helpers (window, v1.4 T2)', () => {
  it('moved reorders one item and ignores moves off the ends', () => {
    assert.deepEqual(moved(['a', 'b', 'c'], 0, 1), ['b', 'a', 'c']);
    assert.deepEqual(moved(['a', 'b', 'c'], 2, -2), ['c', 'a', 'b']);
    assert.deepEqual(moved(['a', 'b', 'c'], 0, -1), ['a', 'b', 'c']);
    assert.deepEqual(moved(['a', 'b', 'c'], 2, 1), ['a', 'b', 'c']);
    assert.deepEqual(moved(['a'], 5, 1), ['a']);
  });

  it('totalPauseMs counts the step delay between steps plus every pause step (validator rule)', () => {
    const steps = [
      { kind: 'action' as const, title: 'A' },
      { kind: 'delay' as const, ms: 300 },
      { kind: 'action' as const, title: 'B' },
    ];
    assert.equal(totalPauseMs(steps, 100), 100 * 2 + 300);
    assert.equal(totalPauseMs(steps.slice(0, 1), 5000), 0);
    assert.equal(totalPauseMs([], 100), 0);
  });

  it('summaryText joins title and detail', () => {
    assert.equal(summaryText({ title: 'Shortcut', detail: '⌘C' }), 'Shortcut · ⌘C');
    assert.equal(summaryText({ title: 'Mute' }), 'Mute');
    assert.equal(summaryText(undefined), '');
  });
});
