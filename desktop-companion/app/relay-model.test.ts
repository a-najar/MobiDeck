import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { formatBytes, isRelayTarget, isTransferId, parseDroppedPaths, parseReceiveInput, relayView, transferRow, withRelaySettings } from './relay-model.ts';
import type { TransferView } from './relay-model.ts';
import { DEFAULT_SETTINGS } from '../src/settings.ts';
import type { MachineSettings } from '../src/settings.ts';

const PEER = { id: 'b0000000-0000-4000-8000-00000000000b', name: 'Gaming PC' };
const view = (over: Partial<TransferView> = {}): TransferView => ({
  id: '0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b',
  direction: 'send',
  purpose: 'files',
  peer: PEER,
  name: 'Photos (3 files)',
  files: 3,
  total: 4 * 1024 * 1024,
  done: 1024 * 1024,
  state: 'active',
  status: 'Sending',
  canReveal: true,
  startedAt: '2026-12-02T10:00:00.000Z',
  ...over,
});

describe('relay window model', () => {
  it('validates every IPC argument', () => {
    assert.equal(isRelayTarget('other'), true);
    assert.equal(isRelayTarget(PEER.id), true);
    for (const bad of ['', 'Other', 'x', 1, null, `${PEER.id} `]) assert.equal(isRelayTarget(bad), false, String(bad));
    assert.equal(isTransferId('0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b'), true);
    assert.equal(isTransferId('0F8E4A2C-1B3D-4E5F-8A9B-0C1D2E3F4A5B'), false);
    assert.deepEqual(parseDroppedPaths(['/a/b', '/a/b', '/c']), ['/a/b', '/c']);
    for (const bad of [[], ['rel/path'], ['/a\nb'], [1], 'x', Array.from({ length: 201 }, (_, i) => `/f${i}`), [`/${'x'.repeat(4096)}`]]) {
      assert.equal(parseDroppedPaths(bad), undefined, JSON.stringify(bad).slice(0, 40));
    }
    assert.deepEqual(parseReceiveInput({ receiveFiles: false, receiveClipboard: true, extra: 1 }), { receiveFiles: false, receiveClipboard: true });
    for (const bad of [null, [], { receiveFiles: 'no', receiveClipboard: true }, { receiveFiles: true }]) assert.equal(parseReceiveInput(bad), undefined);
  });

  it('changes only the relay settings and rejects a bad folder', () => {
    const base = structuredClone(DEFAULT_SETTINGS) as MachineSettings;
    const next = withRelaySettings(base, { receiveClipboard: false });
    assert.deepEqual(next.relay, { receiveFiles: true, receiveClipboard: false });
    assert.deepEqual({ ...next, relay: undefined }, { ...base, relay: undefined });
    assert.equal(withRelaySettings(next, { downloadDir: '/Volumes/X' }).relay?.downloadDir, '/Volumes/X');
    assert.throws(() => withRelaySettings(base, { downloadDir: 'relative' }));
  });

  it('formats rows and the blocked state', () => {
    assert.equal(formatBytes(512), '512 B');
    assert.equal(formatBytes(1536), '1.5 KB');
    assert.equal(formatBytes(300 * 1024 * 1024), '300 MB');
    assert.deepEqual(transferRow(view()), {
      id: view().id,
      direction: 'send',
      peer: 'To Gaming PC',
      name: 'Photos (3 files)',
      size: '4.0 MB · 3 files',
      percent: 25,
      status: 'Sending · 25%',
      active: true,
      canCancel: true,
      canReveal: true,
      tone: 'idle',
    });
    const done = transferRow(view({ direction: 'receive', state: 'done', done: 4 * 1024 * 1024, status: 'Saved' }));
    assert.equal(done.peer, 'From Gaming PC');
    assert.equal(done.tone, 'ok');
    assert.equal(done.canCancel, false);
    assert.equal(transferRow(view({ purpose: 'clipboard', state: 'failed' })).canReveal, false);
    assert.equal(transferRow(view({ total: 0, done: 0, state: 'done' })).percent, 100);
    const receive = { receiveFiles: true, receiveClipboard: true, downloadDir: '/d' };
    assert.match(relayView([], [], receive).sendBlocked ?? '', /Connect your phone/);
    assert.equal(relayView([PEER], [view()], receive).sendBlocked, undefined);
  });
});
