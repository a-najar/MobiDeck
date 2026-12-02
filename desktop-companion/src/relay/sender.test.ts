import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { decodeChunk } from './codec.ts';
import { bufferSource, createSender } from './sender.ts';
import type { Sender } from './sender.ts';
import { FakeLink, until } from '../testing/relay-fakes.ts';
import { manualTimers, settle } from '../testing/clipboard-fakes.ts';
import { MAX_CHUNK_BYTES, SEND_WINDOW_BYTES } from './wire.ts';

const ID = '0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b';
const PEER = { id: 'b1d0c0de-0000-4000-8000-000000000002', name: 'PC' };
const MiB = 1024 * 1024;

const data = (size: number, seed: number): Buffer => Buffer.from(Array.from({ length: size }, (_, i) => (i * 31 + seed) & 0xff));
const sha = (b: Buffer): string => createHash('sha256').update(b).digest('hex');

function setup(files: Buffer[], overrides: { windowBytes?: number } = {}) {
  const link = new FakeLink();
  const timers = manualTimers();
  let changes = 0;
  const sender: Sender = createSender({
    id: ID,
    to: PEER,
    purpose: 'files',
    sources: files.map((f, i) => bufferSource(`f${i}.bin`, f)),
    link,
    setTimer: timers.setTimer,
    onChange: () => changes++,
    ...overrides,
  });
  return { link, timers, sender, changes: () => changes };
}

const sentBytes = (link: FakeLink): number => link.frames.reduce((sum, f) => sum + f.length - 32, 0);

describe('relay sender', () => {
  it('offers, then streams only after xferAccept', async () => {
    const { link, sender } = setup([data(10, 1)]);
    sender.start();
    assert.deepEqual(link.messages[0], { type: 'xferOffer', id: ID, to: PEER.id, purpose: 'files', files: [{ path: 'f0.bin', size: 10 }], total: 10 });
    await settle();
    assert.equal(link.frames.length, 0);
    assert.equal(sender.state(), 'offered');
  });

  it('keeps at most 4 MiB beyond the last xferProgress (window flow control)', async () => {
    const file = data(10 * MiB + 123, 7);
    const { link, sender } = setup([file]);
    sender.start();
    sender.onAccept(link, [{ index: 0, offset: 0 }]);
    await until(() => sentBytes(link) >= SEND_WINDOW_BYTES, 5000, 'a full window');
    await settle();
    assert.equal(sentBytes(link), SEND_WINDOW_BYTES, 'exactly one window, then it waits');
    assert.ok(link.frames.every((f) => f.length - 32 <= MAX_CHUNK_BYTES));

    sender.onProgress(link, 1 * MiB);
    await until(() => sentBytes(link) === 5 * MiB, 5000, 'one more MiB');
    await settle();
    assert.equal(sentBytes(link), 5 * MiB);

    // Progress up to the end lets the rest through, then xferEnd with the hash.
    for (let r = 2 * MiB; r <= file.length; r += MiB) sender.onProgress(link, r);
    sender.onProgress(link, file.length);
    await until(() => link.last('xferEnd') !== undefined, 5000, 'xferEnd');
    assert.equal(sentBytes(link), file.length);
    assert.deepEqual(link.last('xferEnd'), { type: 'xferEnd', id: ID, sha256: [sha(file)] });
    assert.equal(sender.state(), 'finishing');
    // Chunks are contiguous and in order.
    let expected = 0;
    for (const frame of link.frames) {
      const d = decodeChunk(frame);
      assert.ok(d.ok);
      if (d.ok) {
        assert.equal(d.chunk.offset, expected);
        expected += d.chunk.payload.length;
      }
    }
    sender.onDone(true, 'f0.bin');
    assert.equal(sender.state(), 'done');
    assert.equal(sender.saved(), 'f0.bin');
  });

  it('resumes from the accept offsets, file by file, in order', async () => {
    const a = data(300_000, 1);
    const b = data(50_000, 2);
    const { link, sender } = setup([a, b]);
    sender.start();
    sender.onAccept(link, [{ index: 0, offset: 262_144 }, { index: 1, offset: 0 }]);
    await until(() => link.last('xferEnd') !== undefined);
    const chunks = link.frames.map((f) => decodeChunk(f)).map((d) => (d.ok ? [d.chunk.index, d.chunk.offset, d.chunk.payload.length] : []));
    assert.deepEqual(chunks, [[0, 262_144, 300_000 - 262_144], [1, 0, 50_000]]);
    assert.equal(sender.received(), 262_144, 'what the receiver already held counts as received');
  });

  it('a re-accept on a new link (resume) restarts from the new offsets', async () => {
    const file = data(9 * MiB, 3);
    const { link, sender } = setup([file]);
    sender.start();
    sender.onAccept(link, [{ index: 0, offset: 0 }]);
    await until(() => sentBytes(link) === SEND_WINDOW_BYTES);
    sender.linkLost(link);
    assert.equal(sender.state(), 'paused');
    const next = new FakeLink();
    sender.onAccept(next, [{ index: 0, offset: 3 * MiB }]);
    // Held bytes count as received: one full window beyond 3 MiB goes out on the new link.
    await until(() => sentBytes(next) === SEND_WINDOW_BYTES, 5000, 'window on the new link');
    await settle();
    assert.equal(sentBytes(next), SEND_WINDOW_BYTES);
    const first = decodeChunk(next.frames[0]!);
    assert.ok(first.ok && first.chunk.offset === 3 * MiB);
    assert.equal(sender.boundTo(next), true);
  });

  it('a dropped link pauses; after the resume window it fails PEER_GONE', async () => {
    const { link, sender, timers } = setup([data(10, 1)]);
    sender.start();
    sender.linkLost(link);
    assert.equal(sender.state(), 'paused');
    await timers.fire();
    assert.equal(sender.state(), 'failed');
    assert.equal(sender.reason(), 'PEER_GONE');
  });

  it('an offer nobody accepts times out (TIMEOUT, told to the phone)', async () => {
    const { link, sender, timers } = setup([data(10, 1)]);
    sender.start();
    await timers.fire();
    assert.equal(sender.state(), 'failed');
    assert.deepEqual(link.last('xferCancel'), { type: 'xferCancel', id: ID, reason: 'TIMEOUT' });
  });

  it('cancel tells the other side; a cancel or a failed done from it ends the transfer', async () => {
    const one = setup([data(10, 1)]);
    one.sender.start();
    one.sender.cancel();
    assert.deepEqual(one.link.last('xferCancel'), { type: 'xferCancel', id: ID, reason: 'CANCELLED' });
    assert.equal(one.sender.state(), 'cancelled');

    const two = setup([data(10, 1)]);
    two.sender.start();
    two.sender.onCancel('NO_SPACE');
    assert.equal(two.sender.state(), 'failed');
    assert.equal(two.sender.reason(), 'NO_SPACE');

    const three = setup([data(10, 1)]);
    three.sender.start();
    three.sender.onAccept(three.link, [{ index: 0, offset: 0 }]);
    await until(() => three.link.last('xferEnd') !== undefined);
    three.sender.onDone(false, 'HASH_MISMATCH');
    assert.equal(three.sender.state(), 'failed');
  });

  it('a resume offset past the end of a file is an error', () => {
    const { link, sender } = setup([data(10, 1)]);
    sender.start();
    sender.onAccept(link, [{ index: 0, offset: 11 }]);
    assert.equal(sender.state(), 'failed');
    assert.equal(link.last('xferCancel')?.reason, 'ERROR');
  });

  it('empty files: accept → xferEnd right away', async () => {
    const { link, sender } = setup([Buffer.alloc(0)]);
    sender.start();
    sender.onAccept(link, [{ index: 0, offset: 0 }]);
    await until(() => link.last('xferEnd') !== undefined);
    assert.equal(link.frames.length, 0);
  });
});
