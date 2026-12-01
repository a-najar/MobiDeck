import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createKeyStateHub } from './hub.ts';
import type { KeyStateMessage } from '../protocol.ts';

function manualClock() {
  let t = 1000;
  const timers: Array<{ at: number; fn: () => void; cancelled: boolean }> = [];
  return {
    now: () => t,
    setTimer: (fn: () => void, ms: number) => {
      const timer = { at: t + ms, fn, cancelled: false };
      timers.push(timer);
      return { cancel: () => (timer.cancelled = true) };
    },
    advance(ms: number) {
      t += ms;
      for (const timer of timers.splice(0)) {
        if (timer.cancelled) continue;
        if (timer.at <= t) timer.fn();
        else timers.push(timer);
      }
    },
  };
}

describe('key-state hub (v1.4)', () => {
  it('replaces each override as a whole; id-only clears', () => {
    const hub = createKeyStateHub({ minIntervalMs: 0 });
    hub.set([{ id: 'a', label: 'A', on: true }]);
    hub.set([{ id: 'a', caption: 'x' }]);
    assert.deepEqual(hub.snapshot(), [{ id: 'a', caption: 'x' }]);
    hub.set([{ id: 'a' }]);
    assert.deepEqual(hub.snapshot(), []);
  });

  it('coalesces broadcasts to one per interval, latest value per key wins', () => {
    const clock = manualClock();
    const hub = createKeyStateHub({ minIntervalMs: 100, now: clock.now, setTimer: clock.setTimer });
    const sent: KeyStateMessage[] = [];
    hub.subscribe((m) => sent.push(m));
    hub.set([{ id: 'cpu', value: 0.1 }]); // first one goes out immediately
    hub.set([{ id: 'cpu', value: 0.2 }]);
    hub.set([{ id: 'cpu', value: 0.3 }, { id: 'ram', value: 0.5 }]);
    assert.equal(sent.length, 1);
    clock.advance(99);
    assert.equal(sent.length, 1);
    clock.advance(1);
    assert.deepEqual(sent, [
      { type: 'keyState', keys: [{ id: 'cpu', value: 0.1 }] },
      { type: 'keyState', keys: [{ id: 'cpu', value: 0.3 }, { id: 'ram', value: 0.5 }] },
    ]);
  });

  it('snapshot messages: replace:true, filtered to layout keys, chunked at 128', () => {
    const hub = createKeyStateHub({ minIntervalMs: 0 });
    hub.set(Array.from({ length: 130 }, (_, i) => ({ id: `k${i}`, badge: i + 1 })));
    const all = hub.snapshotMessages();
    assert.equal(all.length, 2);
    assert.equal(all[0]!.replace, true);
    assert.equal(all[1]!.replace, undefined);
    assert.equal(all[0]!.keys.length + all[1]!.keys.length, 130);
    assert.deepEqual(hub.snapshotMessages(new Set(['k1'])), [{ type: 'keyState', replace: true, keys: [{ id: 'k1', badge: 2 }] }]);
    hub.clearAll();
    assert.deepEqual(hub.snapshotMessages(), []);
  });

  it('serves override images only while an override references them', () => {
    const hub = createKeyStateHub({ minIntervalMs: 0 });
    const hash = 'a'.repeat(64);
    hub.set([{ id: 'np', label: 'Song', image: hash, imageBytes: Buffer.from('png') }]);
    assert.deepEqual(hub.imageBytes(hash), Buffer.from('png'));
    hub.set([{ id: 'np', label: 'Next song' }]);
    assert.equal(hub.imageBytes(hash), undefined);
  });

  it('normalises what providers write (long labels, out-of-range values)', () => {
    const hub = createKeyStateHub({ minIntervalMs: 0 });
    hub.set([{ id: 'k', label: 'x'.repeat(50), value: -2 }]);
    const [state] = hub.snapshot();
    assert.equal(state!.label!.length, 24);
    assert.equal(state!.value, 0);
  });
});
