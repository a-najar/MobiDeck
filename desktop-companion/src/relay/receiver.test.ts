// Receiver against the real file system in a temp dir (statfs and the clock are injected).
// Nothing here touches ~/Downloads or the real clipboard.

import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { nodeRelayFs } from './deps.ts';
import type { RelayFs } from './deps.ts';
import { checkIncomingOffer, cleanupPartials, createReceiver, partialDirOf } from './receiver.ts';
import type { Receiver, ReceiveSettings } from './receiver.ts';
import type { XferOfferIn } from './wire.ts';
import { FakeLink, FakeNotifier, FakeRelayClipboard, until } from '../testing/relay-fakes.ts';
import { manualTimers } from '../testing/clipboard-fakes.ts';

const ID = '0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b';
const FROM = { id: 'b1d0c0de-0000-4000-8000-000000000001', name: 'MacBook Pro' };
const MiB = 1024 * 1024;
const AT = new Date(2026, 11, 2, 14, 30);

const dirs: string[] = [];
afterEach(() => {
  for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
});
function tempDir(): string {
  const dir = mkdtempSync(join(tmpdir(), 'mobideck-recv-'));
  dirs.push(dir);
  return dir;
}

const data = (size: number, seed: number): Buffer => Buffer.from(Array.from({ length: size }, (_, i) => (i * 7 + seed) & 0xff));
const sha = (b: Buffer): string => createHash('sha256').update(b).digest('hex');

function offerOf(files: Array<{ path: string; data: Buffer }>, extra: Partial<XferOfferIn> = {}): XferOfferIn {
  return { type: 'xferOffer', id: ID, from: FROM, purpose: 'files', files: files.map((f) => ({ path: f.path, size: f.data.length })), total: files.reduce((s, f) => s + f.data.length, 0), ...extra };
}

function setup(offer: XferOfferIn, options: { downloadDir?: string; clipboard?: FakeRelayClipboard; platform?: 'mac' | 'windows' } = {}) {
  const downloadDir = options.downloadDir ?? join(tempDir(), 'MobiDeck');
  const link = new FakeLink();
  const notifier = new FakeNotifier();
  const timers = manualTimers();
  const receiver: Receiver = createReceiver({
    offer,
    link,
    fs: nodeRelayFs,
    downloadDir,
    platform: options.platform ?? 'mac',
    ...(options.clipboard ? { clipboard: options.clipboard } : {}),
    notify: notifier.notify,
    now: () => AT,
    setTimer: timers.setTimer,
    onChange: () => {},
  });
  return { downloadDir, link, notifier, timers, receiver };
}

/** Sends a file in chunks of `size` from `from`. */
function sendFile(receiver: Receiver, link: FakeLink, index: number, file: Buffer, from = 0, size = 256 * 1024): void {
  for (let offset = from; offset < file.length; offset += size) {
    receiver.onChunk(link, { id: ID, index, offset, payload: file.subarray(offset, Math.min(file.length, offset + size)) });
  }
}

const settingsFor = (downloadDir: string, extra: Partial<ReceiveSettings> = {}): ReceiveSettings => ({ receiveFiles: true, receiveClipboard: true, downloadDir, ...extra });

describe('checkIncomingOffer', () => {
  it('settings off → DISABLED (files and clipboard separately)', async () => {
    const dir = tempDir();
    const files = offerOf([{ path: 'a.txt', data: data(5, 1) }]);
    const clip: XferOfferIn = { ...offerOf([{ path: 'clipboard.txt', data: data(5, 1) }]), purpose: 'clipboard', clip: { kind: 'text' } };
    const clipboard = new FakeRelayClipboard();
    assert.equal((await checkIncomingOffer(files, { settings: settingsFor(dir, { receiveFiles: false }), fs: nodeRelayFs }) as { reason: string }).reason, 'DISABLED');
    assert.deepEqual(await checkIncomingOffer(clip, { settings: settingsFor(dir, { receiveFiles: false }), fs: nodeRelayFs, clipboard }), { ok: true });
    assert.equal((await checkIncomingOffer(clip, { settings: settingsFor(dir, { receiveClipboard: false }), fs: nodeRelayFs, clipboard }) as { reason: string }).reason, 'DISABLED');
    assert.deepEqual(await checkIncomingOffer(files, { settings: settingsFor(dir, { receiveClipboard: false }), fs: nodeRelayFs }), { ok: true });
  });

  it('needs free space for total + 64 MiB (NO_SPACE), via the injected statfs', async () => {
    const dir = join(tempDir(), 'dl');
    let free = 0;
    const fs: RelayFs = { ...nodeRelayFs, freeBytes: async () => free };
    const offer = offerOf([{ path: 'a.bin', data: data(1000, 1) }]);
    free = 1000 + 64 * MiB - 1;
    assert.equal((await checkIncomingOffer(offer, { settings: settingsFor(dir), fs }) as { reason: string }).reason, 'NO_SPACE');
    free = 1000 + 64 * MiB;
    assert.deepEqual(await checkIncomingOffer(offer, { settings: settingsFor(dir), fs }), { ok: true });
    assert.ok(existsSync(dir), 'the download folder is created');
  });

  it('limits and paths: TOO_LARGE, BAD_PATH; clipboard shape, size and support', async () => {
    const dir = tempDir();
    const ctx = { settings: settingsFor(dir), fs: { ...nodeRelayFs, freeBytes: async () => 2 ** 40 } };
    const reason = async (offer: XferOfferIn, clipboard?: FakeRelayClipboard): Promise<string | undefined> => {
      const v = await checkIncomingOffer(offer, { ...ctx, ...(clipboard ? { clipboard } : {}) });
      return v.ok ? undefined : v.reason;
    };
    assert.equal(await reason({ ...offerOf([]), files: [{ path: '../x', size: 1 }], total: 1 }), 'BAD_PATH');
    assert.equal(await reason({ ...offerOf([]), files: [{ path: 'x', size: 2 ** 31 + 1 }], total: 2 ** 31 + 1 }), 'TOO_LARGE');
    const textClip = (size: number, path = 'clipboard.txt'): XferOfferIn => ({ ...offerOf([]), purpose: 'clipboard', clip: { kind: 'text' }, files: [{ path, size }], total: size });
    assert.equal(await reason(textClip(16 * MiB + 1), new FakeRelayClipboard()), 'TOO_LARGE');
    assert.equal(await reason(textClip(10, 'notes.txt'), new FakeRelayClipboard()), 'BAD_PATH');
    assert.equal(await reason(textClip(10)), 'UNSUPPORTED', 'no clipboard adapter');
    const image: XferOfferIn = { ...textClip(10, 'clipboard.png'), clip: { kind: 'image' } };
    assert.equal(await reason(image, new FakeRelayClipboard({ images: false })), 'UNSUPPORTED', 'the CLI cannot write images');
    assert.equal(await reason(image, new FakeRelayClipboard()), undefined);
  });
});

describe('relay receiver', () => {
  it('receives a folder: progress every MiB, verified, placed under "<computer> <date>", partials gone', async () => {
    const a = data(2 * MiB + 17, 1);
    const b = data(300, 2);
    const offer = offerOf([{ path: 'Trip/a.bin', data: a }, { path: 'Trip/sub/b.txt', data: b }]);
    const { receiver, link, downloadDir, notifier } = setup(offer);
    await receiver.begin();
    assert.deepEqual(link.messages[0], { type: 'xferAccept', id: ID, resume: [{ index: 0, offset: 0 }, { index: 1, offset: 0 }] });
    sendFile(receiver, link, 0, a);
    sendFile(receiver, link, 1, b);
    await until(() => receiver.received() === a.length + b.length);
    const progress = link.ofType('xferProgress').map((p) => p.received);
    assert.deepEqual(progress, [MiB, 2 * MiB, a.length + b.length], 'at least every MiB, and at the end');
    receiver.onEnd(link, [sha(a), sha(b)]);
    await until(() => receiver.state() === 'done');
    const folder = 'MacBook Pro 2026-12-02 14.30';
    assert.deepEqual(link.last('xferDone'), { type: 'xferDone', id: ID, ok: true, saved: folder });
    assert.ok(readFileSync(join(downloadDir, folder, 'Trip', 'a.bin')).equals(a));
    assert.ok(readFileSync(join(downloadDir, folder, 'Trip', 'sub', 'b.txt')).equals(b));
    assert.equal(existsSync(partialDirOf(downloadDir, ID)), false);
    assert.deepEqual(notifier.notices, [{ title: 'MobiDeck', body: '2 files from MacBook Pro' }]);
    assert.equal(receiver.savedPath(), join(downloadDir, folder));
  });

  it('never overwrites: a single file gets " (2)", " (3)"… before the extension', async () => {
    const file = data(10, 3);
    const downloadDir = join(tempDir(), 'MobiDeck');
    mkdirSync(downloadDir);
    writeFileSync(join(downloadDir, 'report.pdf'), 'old');
    writeFileSync(join(downloadDir, 'report (2).pdf'), 'older');
    const { receiver, link } = setup(offerOf([{ path: 'report.pdf', data: file }]), { downloadDir });
    await receiver.begin();
    sendFile(receiver, link, 0, file);
    receiver.onEnd(link, [sha(file)]);
    await until(() => receiver.state() === 'done');
    assert.equal(receiver.saved(), 'report (3).pdf');
    assert.equal(readFileSync(join(downloadDir, 'report.pdf'), 'utf8'), 'old');
    assert.ok(readFileSync(join(downloadDir, 'report (3).pdf')).equals(file));
  });

  it('a folder that exists already gets " (2)" too', async () => {
    const downloadDir = join(tempDir(), 'MobiDeck');
    mkdirSync(join(downloadDir, 'MacBook Pro 2026-12-02 14.30'), { recursive: true });
    const x = data(5, 1);
    const { receiver, link } = setup(offerOf([{ path: 'd/x', data: x }]), { downloadDir });
    await receiver.begin();
    sendFile(receiver, link, 0, x);
    receiver.onEnd(link, [sha(x)]);
    await until(() => receiver.state() === 'done');
    assert.equal(receiver.saved(), 'MacBook Pro 2026-12-02 14.30 (2)');
  });

  it('hash mismatch → xferDone HASH_MISMATCH, partial data deleted, nothing placed', async () => {
    const file = data(1000, 4);
    const { receiver, link, downloadDir, notifier } = setup(offerOf([{ path: 'a.bin', data: file }]));
    await receiver.begin();
    sendFile(receiver, link, 0, file);
    receiver.onEnd(link, [sha(Buffer.from('something else'))]);
    await until(() => receiver.state() === 'failed');
    assert.deepEqual(link.last('xferDone'), { type: 'xferDone', id: ID, ok: false, reason: 'HASH_MISMATCH' });
    await until(() => !existsSync(partialDirOf(downloadDir, ID)), 2000, 'partial cleanup');
    assert.deepEqual(readdirSync(downloadDir).filter((n) => n !== '.partial'), []);
    assert.equal(notifier.notices.length, 0);
  });

  it('resumes from partial data on disk (e.g. after a restart) and verifies the whole file', async () => {
    const file = data(700_000, 5);
    const offer = offerOf([{ path: 'big.bin', data: file }]);
    const first = setup(offer);
    await first.receiver.begin();
    sendFile(first.receiver, first.link, 0, file.subarray(0, 524_288));
    await until(() => first.receiver.received() === 524_288);
    first.receiver.dispose(); // the process "stops"

    const second = setup(offer, { downloadDir: first.downloadDir });
    await second.receiver.begin();
    assert.deepEqual(second.link.messages[0], { type: 'xferAccept', id: ID, resume: [{ index: 0, offset: 524_288 }] });
    sendFile(second.receiver, second.link, 0, file, 524_288);
    second.receiver.onEnd(second.link, [sha(file)]);
    await until(() => second.receiver.state() === 'done');
    assert.ok(readFileSync(join(first.downloadDir, 'big.bin')).equals(file));
  });

  it('partial data from a different offer under the same id is discarded', async () => {
    const file = data(1000, 6);
    const first = setup(offerOf([{ path: 'x.bin', data: data(900, 1) }]));
    await first.receiver.begin();
    sendFile(first.receiver, first.link, 0, data(900, 1).subarray(0, 500));
    await until(() => first.receiver.received() === 500);
    first.receiver.dispose();
    const second = setup(offerOf([{ path: 'x.bin', data: file }]), { downloadDir: first.downloadDir });
    await second.receiver.begin();
    assert.deepEqual(second.link.messages[0], { type: 'xferAccept', id: ID, resume: [{ index: 0, offset: 0 }] });
  });

  it('after a re-offer, a resent chunk below what is held is skipped (not an error)', async () => {
    const file = data(600_000, 7);
    const { receiver, link } = setup(offerOf([{ path: 'f.bin', data: file }]));
    await receiver.begin();
    sendFile(receiver, link, 0, file.subarray(0, 300_000), 0, 100_000);
    await until(() => receiver.received() === 300_000);
    const next = new FakeLink();
    receiver.reoffer(next);
    await until(() => next.last('xferAccept') !== undefined);
    assert.deepEqual(next.last('xferAccept')?.resume, [{ index: 0, offset: 300_000 }]);
    // An old chunk overlapping what is held (250k..350k), then the rest.
    receiver.onChunk(next, { id: ID, index: 0, offset: 250_000, payload: file.subarray(250_000, 350_000) });
    sendFile(receiver, next, 0, file, 350_000, 100_000);
    receiver.onEnd(next, [sha(file)]);
    await until(() => receiver.state() === 'done');
  });

  it('a gap, an unknown index or a chunk past the declared size cancels with ERROR and cleans up', async () => {
    for (const bad of [
      { index: 0, offset: 10, payload: Buffer.alloc(5) }, // gap
      { index: 3, offset: 0, payload: Buffer.alloc(5) }, // unknown index
      { index: 0, offset: 0, payload: Buffer.alloc(101) }, // past the size
    ]) {
      const { receiver, link, downloadDir } = setup(offerOf([{ path: 'a', data: data(100, 1) }]));
      await receiver.begin();
      receiver.onChunk(link, { id: ID, ...bad });
      await until(() => receiver.state() === 'failed');
      assert.deepEqual(link.last('xferCancel'), { type: 'xferCancel', id: ID, reason: 'ERROR' });
      await until(() => !existsSync(partialDirOf(downloadDir, ID)), 2000, 'cleanup');
    }
  });

  it('a dropped link pauses; after the resume window: PEER_GONE and the partial data is deleted', async () => {
    const { receiver, link, timers, downloadDir } = setup(offerOf([{ path: 'a', data: data(100, 1) }]));
    await receiver.begin();
    receiver.onChunk(link, { id: ID, index: 0, offset: 0, payload: data(100, 1).subarray(0, 50) });
    await until(() => receiver.received() === 50);
    receiver.linkLost(link);
    assert.equal(receiver.state(), 'paused');
    await timers.fire();
    await until(() => receiver.state() === 'failed');
    assert.equal(receiver.reason(), 'PEER_GONE');
    await until(() => !existsSync(partialDirOf(downloadDir, ID)), 2000, 'cleanup');
  });

  it('a cancel from the other side deletes the partial data', async () => {
    const { receiver, link, downloadDir } = setup(offerOf([{ path: 'a', data: data(100, 1) }]));
    await receiver.begin();
    receiver.onChunk(link, { id: ID, index: 0, offset: 0, payload: data(100, 1).subarray(0, 50) });
    receiver.onCancel('CANCELLED');
    assert.equal(receiver.state(), 'cancelled');
    await until(() => !existsSync(partialDirOf(downloadDir, ID)), 2000, 'cleanup');
  });

  it('clipboard text: written to the clipboard only after the hash checks out, never to disk', async () => {
    const text = 'héllo → wörld ✓';
    const bytes = Buffer.from(text, 'utf8');
    const offer: XferOfferIn = { ...offerOf([{ path: 'clipboard.txt', data: bytes }]), purpose: 'clipboard', clip: { kind: 'text' } };

    const bad = setup(offer, { clipboard: new FakeRelayClipboard() });
    const badClipboard = new FakeRelayClipboard();
    const badRun = setup(offer, { clipboard: badClipboard, downloadDir: bad.downloadDir });
    await badRun.receiver.begin();
    sendFile(badRun.receiver, badRun.link, 0, bytes);
    badRun.receiver.onEnd(badRun.link, [sha(Buffer.from('x'))]);
    await until(() => badRun.receiver.state() === 'failed');
    assert.deepEqual(badClipboard.written, []);

    const clipboard = new FakeRelayClipboard();
    const { receiver, link, downloadDir, notifier } = setup(offer, { clipboard });
    await receiver.begin();
    sendFile(receiver, link, 0, bytes);
    await until(() => receiver.received() === bytes.length);
    assert.deepEqual(clipboard.written, [], 'nothing before xferEnd');
    receiver.onEnd(link, [sha(bytes)]);
    await until(() => receiver.state() === 'done');
    assert.deepEqual(clipboard.written, [{ kind: 'text', text }]);
    assert.deepEqual(link.last('xferDone'), { type: 'xferDone', id: ID, ok: true, saved: 'clipboard' });
    assert.equal(existsSync(downloadDir), false, 'clipboard data never touches the disk');
    assert.deepEqual(notifier.notices, [{ title: 'MobiDeck', body: 'Clipboard from MacBook Pro: paste with ⌘V' }]);
    assert.ok(!JSON.stringify(notifier.notices).includes('wörld'), 'no clipboard text in notifications');
  });

  it('clipboard image: must be a PNG', async () => {
    const notPng = Buffer.from('definitely not a png');
    const offer: XferOfferIn = { ...offerOf([{ path: 'clipboard.png', data: notPng }]), purpose: 'clipboard', clip: { kind: 'image' } };
    const clipboard = new FakeRelayClipboard();
    const { receiver, link } = setup(offer, { clipboard });
    await receiver.begin();
    sendFile(receiver, link, 0, notPng);
    receiver.onEnd(link, [sha(notPng)]);
    await until(() => receiver.state() === 'failed');
    assert.deepEqual(clipboard.written, []);
  });

  it('Windows: names with characters Windows forbids are saved with _', async () => {
    const file = data(3, 1);
    const { receiver, link, downloadDir } = setup(offerOf([{ path: 'what?.txt', data: file }]), { platform: 'windows' });
    await receiver.begin();
    sendFile(receiver, link, 0, file);
    receiver.onEnd(link, [sha(file)]);
    await until(() => receiver.state() === 'done');
    assert.equal(receiver.saved(), 'what_.txt');
    assert.ok(existsSync(join(downloadDir, 'what_.txt')));
  });
});

describe('cleanupPartials', () => {
  it('deletes partial transfers whose newest file is older than 24 h, keeps the rest', async () => {
    const downloadDir = tempDir();
    const old = join(downloadDir, '.partial', 'old');
    const fresh = join(downloadDir, '.partial', 'fresh');
    mkdirSync(old, { recursive: true });
    mkdirSync(fresh, { recursive: true });
    writeFileSync(join(old, '0'), 'x');
    writeFileSync(join(fresh, '0'), 'x');
    const now = Date.now();
    const twoDaysAgo = new Date(now - 48 * 3600 * 1000);
    utimesSync(join(old, '0'), twoDaysAgo, twoDaysAgo);
    utimesSync(old, twoDaysAgo, twoDaysAgo);
    assert.equal(await cleanupPartials(nodeRelayFs, downloadDir, now), 1);
    assert.equal(existsSync(old), false);
    assert.equal(existsSync(fresh), true);
    assert.equal(await cleanupPartials(nodeRelayFs, join(downloadDir, 'missing'), now), 0);
  });
});
