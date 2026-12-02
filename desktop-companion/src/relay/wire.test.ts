import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { parseClientMessage } from '../protocol.ts';
import { MAX_PEERS, describeReason, knownReason, parseRelayMessage } from './wire.ts';
import type { RelayMessageType } from './wire.ts';

const ID = '0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b';
const SERVER = 'b1d0c0de-0000-4000-8000-000000000001';
const HASH = 'a'.repeat(64);

function ok(type: RelayMessageType, data: Record<string, unknown>): unknown {
  const r = parseRelayMessage(type, { type, ...data });
  if (!r.ok) assert.fail(`${type}: ${r.reason}`);
  return r.message;
}

function bad(type: RelayMessageType, data: Record<string, unknown>): { reason: string; id?: string } {
  const r = parseRelayMessage(type, { type, ...data });
  assert.equal(r.ok, false, `${type} ${JSON.stringify(data)} should be rejected`);
  return r as { reason: string; id?: string };
}

const offer = (extra: Record<string, unknown> = {}): Record<string, unknown> => ({
  id: ID,
  from: { id: SERVER, name: 'MacBook' },
  purpose: 'files',
  files: [{ path: 'a.txt', size: 3 }],
  total: 3,
  ...extra,
});

describe('relay validators', () => {
  it('peers: list of {id, name}, de-duplicated, ids lowercased', () => {
    assert.deepEqual(ok('peers', { peers: [] }), { type: 'peers', peers: [] });
    assert.deepEqual(ok('peers', { peers: [{ id: SERVER.toUpperCase(), name: 'PC' }, { id: SERVER, name: 'again' }] }), { type: 'peers', peers: [{ id: SERVER, name: 'PC' }] });
    bad('peers', {});
    bad('peers', { peers: 'x' });
    bad('peers', { peers: [{ id: 'nope', name: 'PC' }] });
    bad('peers', { peers: [{ id: SERVER, name: '' }] });
    bad('peers', { peers: [{ id: SERVER, name: 'a\u0007b' }] });
    bad('peers', { peers: [{ id: SERVER, name: 'x'.repeat(129) }] });
    bad('peers', { peers: Array.from({ length: MAX_PEERS + 1 }, (_, i) => ({ id: SERVER.replace(/1$/, String(i % 10)), name: 'P' })) });
  });

  it('clipRequest: requestId and a serverId', () => {
    assert.deepEqual(ok('clipRequest', { requestId: 'r1', to: SERVER }), { type: 'clipRequest', requestId: 'r1', to: SERVER });
    bad('clipRequest', { to: SERVER });
    bad('clipRequest', { requestId: '', to: SERVER });
    bad('clipRequest', { requestId: 'x'.repeat(129), to: SERVER });
    bad('clipRequest', { requestId: 'r', to: 'other' });
  });

  it('xferOffer: shape only (limits and paths are the receiver’s job)', () => {
    assert.deepEqual(ok('xferOffer', offer()), { type: 'xferOffer', ...offer() });
    // Semantic problems still parse: the receiver answers them with xferCancel.
    ok('xferOffer', offer({ files: [{ path: '../evil', size: 1 }], total: 99 }));
    ok('xferOffer', offer({ purpose: 'clipboard', clip: { kind: 'text' }, files: [{ path: 'clipboard.txt', size: 3 }], requestId: 'r' }));
    assert.equal(bad('xferOffer', offer({ id: ID.toUpperCase() })).id, undefined, 'uppercase ids are not transfer ids');
    for (const extra of [
      { from: { id: SERVER } },
      { from: undefined },
      { purpose: 'zip' },
      { files: [] },
      { files: [{ path: 3, size: 1 }] },
      { files: [{ path: 'a', size: -1 }] },
      { files: [{ path: 'a', size: 1.5 }] },
      { total: '3' },
      { purpose: 'clipboard' }, // without clip
      { clip: { kind: 'video' } },
      { requestId: 7 },
    ]) {
      assert.equal(bad('xferOffer', offer(extra)).id, ID, JSON.stringify(extra));
    }
  });

  it('xferAccept / xferProgress / xferEnd', () => {
    assert.deepEqual(ok('xferAccept', { id: ID, resume: [{ index: 0, offset: 10 }] }), { type: 'xferAccept', id: ID, resume: [{ index: 0, offset: 10 }] });
    bad('xferAccept', { id: ID });
    bad('xferAccept', { id: ID, resume: [{ index: -1, offset: 0 }] });
    bad('xferAccept', { id: ID, resume: [{ index: 0, offset: 'x' }] });
    assert.deepEqual(ok('xferProgress', { id: ID, received: 0 }), { type: 'xferProgress', id: ID, received: 0 });
    bad('xferProgress', { id: ID, received: -1 });
    bad('xferProgress', { id: ID, received: Number.MAX_SAFE_INTEGER + 2 });
    assert.deepEqual(ok('xferEnd', { id: ID, sha256: [HASH] }), { type: 'xferEnd', id: ID, sha256: [HASH] });
    bad('xferEnd', { id: ID, sha256: ['A'.repeat(64)] });
    bad('xferEnd', { id: ID, sha256: 'x' });
  });

  it('xferDone / xferCancel', () => {
    assert.deepEqual(ok('xferDone', { id: ID, ok: true, saved: 'a.txt' }), { type: 'xferDone', id: ID, ok: true, saved: 'a.txt' });
    assert.deepEqual(ok('xferDone', { id: ID, ok: false, reason: 'HASH_MISMATCH' }), { type: 'xferDone', id: ID, ok: false, reason: 'HASH_MISMATCH' });
    bad('xferDone', { id: ID, ok: true });
    bad('xferDone', { id: ID, ok: false, reason: 'lower' });
    bad('xferDone', { id: ID, ok: 'yes' });
    assert.deepEqual(ok('xferCancel', { id: ID, reason: 'CANCELLED' }), { type: 'xferCancel', id: ID, reason: 'CANCELLED' });
    assert.deepEqual(ok('xferCancel', { id: ID, reason: 'EMPTY_CLIPBOARD', requestId: 'r' }), { type: 'xferCancel', id: ID, reason: 'EMPTY_CLIPBOARD', requestId: 'r' });
    // Unknown codes from a newer peer still parse (shown as a generic error).
    ok('xferCancel', { id: ID, reason: 'FUTURE_CODE' });
    bad('xferCancel', { id: ID });
    bad('xferCancel', { id: 'nope', reason: 'ERROR' });
  });

  it('parseClientMessage routes relay types and reports BAD_MESSAGE with the type', () => {
    const r = parseClientMessage(JSON.stringify({ type: 'xferProgress', id: ID, received: 5 }));
    assert.deepEqual(r, { ok: true, message: { type: 'xferProgress', id: ID, received: 5 } });
    const b = parseClientMessage(JSON.stringify({ type: 'peers' }));
    assert.equal(b.ok, false);
    if (!b.ok) assert.equal(b.type, 'peers');
  });

  it('reason codes', () => {
    assert.equal(knownReason('NO_SPACE'), 'NO_SPACE');
    assert.equal(knownReason('WHATEVER'), 'ERROR');
    assert.match(describeReason('DISABLED'), /turned off/);
  });
});
