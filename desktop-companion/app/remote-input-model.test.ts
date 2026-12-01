import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { mergeRemoteInput, remoteInputView } from './remote-input-model.ts';
import type { MachineSettings } from '../src/settings.ts';

const current: MachineSettings = {
  clipboardHistory: { enabled: true, maxItems: 5 },
  remoteInput: { enabled: false, pointerSpeed: 1 },
  activeProfile: 'work',
};

describe('remote input window model', () => {
  it('view carries the limits for the speed slider', () => {
    assert.deepEqual(remoteInputView({ enabled: true, pointerSpeed: 1.5 }), { enabled: true, pointerSpeed: 1.5, minPointerSpeed: 0.25, maxPointerSpeed: 4 });
  });

  it('merge changes only remoteInput and keeps every other machine setting', () => {
    const result = mergeRemoteInput(current, { enabled: true, pointerSpeed: 2 });
    assert.deepEqual(result, {
      ok: true,
      settings: { clipboardHistory: { enabled: true, maxItems: 5 }, remoteInput: { enabled: true, pointerSpeed: 2 }, activeProfile: 'work' },
    });
  });

  it('merge rejects malformed or out-of-range requests', () => {
    assert.equal(mergeRemoteInput(current, null).ok, false);
    assert.equal(mergeRemoteInput(current, [true]).ok, false);
    assert.equal(mergeRemoteInput(current, { enabled: 'yes', pointerSpeed: 1 }).ok, false);
    assert.equal(mergeRemoteInput(current, { enabled: true, pointerSpeed: 9 }).ok, false);
    assert.equal(mergeRemoteInput(current, { enabled: true, pointerSpeed: Number.NaN }).ok, false);
  });
});
