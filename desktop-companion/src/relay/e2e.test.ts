// v1.6 end to end over real sockets: two companions (A, B) on ephemeral 127.0.0.1 ports with temp
// homes, and a fake phone (testing/fake-router.ts) connected to both that routes everything as the
// plan says. Fake clipboards and notifiers only; files land in temp download folders.

import { describe, it, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startCompanion } from '../companion.ts';
import type { CompanionHandle } from '../companion.ts';
import { FakeRouter } from '../testing/fake-router.ts';
import { FakeNotifier, FakeRelayClipboard, until } from '../testing/relay-fakes.ts';

const EXAMPLE = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'examples', 'profile.example.json');
const silent = { info() {}, warn() {}, error() {} };
const MiB = 1024 * 1024;
const A_ID = 'a0000000-0000-4000-8000-00000000000a';
const B_ID = 'b0000000-0000-4000-8000-00000000000b';

interface Computer {
  handle: CompanionHandle;
  clipboard: FakeRelayClipboard;
  notifier: FakeNotifier;
  home: string;
  downloads: string;
}

let dirs: string[] = [];
let computers: Computer[] = [];
let router: FakeRouter;

function tempDir(prefix: string): string {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  dirs.push(dir);
  return dir;
}

async function startComputer(serverId: string, serverName: string): Promise<Computer> {
  const dataDir = tempDir('mobideck-e2e-data-');
  const home = tempDir('mobideck-e2e-home-');
  writeFileSync(join(dataDir, 'server.json'), JSON.stringify({ serverId, serverName }));
  // A key that sends the clipboard to "the other computer".
  writeFileSync(
    join(dataDir, 'profile.json'),
    JSON.stringify({ name: 'E2E', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [{ id: 'send-clip', slot: 0, label: 'Send', action: { type: 'sendClipboard', to: 'other' } }] }] }),
  );
  const clipboard = new FakeRelayClipboard();
  const notifier = new FakeNotifier();
  const handle = await startCompanion({
    dataDir,
    port: 0,
    host: '127.0.0.1',
    exampleProfilePath: EXAMPLE,
    logger: silent,
    platform: 'mac',
    advertise: false,
    responsibleApp: 'TestTerm',
    executor: { run: async () => ({ ok: true }) },
    imageLoader: { load: async () => Buffer.alloc(0) },
    strip: { frontmost: undefined, levels: undefined, sliders: [], loadAppIcon: async () => undefined },
    relay: { clipboard, notify: notifier.notify, home },
  });
  const computer = { handle, clipboard, notifier, home, downloads: join(home, 'Downloads', 'MobiDeck') };
  computers.push(computer);
  return computer;
}

const data = (size: number, seed: number): Buffer => {
  const b = Buffer.allocUnsafe(size);
  for (let i = 0; i < size; i++) b[i] = (i * 131 + seed * 17 + (i >> 9)) & 0xff;
  return b;
};
const sha = (b: Buffer): string => createHash('sha256').update(b).digest('hex');

/** A folder "Holiday" with 3 files (~4.3 MiB: more than one 4 MiB window, many 256 KiB chunks). */
function makeFolder(root: string): Record<string, Buffer> {
  const files: Record<string, Buffer> = {
    'Holiday/beach.jpg': data(2 * MiB + 12_345, 1),
    'Holiday/notes/day 1.txt': data(700_001, 2),
    'Holiday/video.mov': data(MiB + MiB / 2 + 3, 3),
  };
  for (const [rel, bytes] of Object.entries(files)) {
    mkdirSync(dirname(join(root, rel)), { recursive: true });
    writeFileSync(join(root, rel), bytes);
  }
  return files;
}

function receivedFolder(computer: Computer, fromName: string): string {
  const name = readdirSync(computer.downloads).find((n) => n.startsWith(`${fromName} `));
  assert.ok(name, `a "${fromName} <date>" folder in ${readdirSync(computer.downloads).join(', ')}`);
  return join(computer.downloads, name);
}

describe('relay end to end (two companions, fake phone router)', () => {
  let a: Computer;
  let b: Computer;

  beforeEach(async () => {
    a = await startComputer(A_ID, 'Computer A');
    b = await startComputer(B_ID, 'Computer B');
    router = new FakeRouter();
    await router.pair(a.handle.port, a.handle.pairingCode);
    await router.pair(b.handle.port, b.handle.pairingCode);
    router.sendPeers();
    await until(() => a.handle.relay.peers().length === 1 && b.handle.relay.peers().length === 1, 5000, 'peers');
  });

  afterEach(async () => {
    router.close();
    for (const c of computers.splice(0)) await c.handle.stop();
    for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
  });

  it('sends a 3-file folder from A to B: chunks, window, hashes, placement and notifications', async () => {
    assert.deepEqual(a.handle.relay.peers(), [{ id: B_ID, name: 'Computer B' }]);
    const source = tempDir('mobideck-e2e-src-');
    const files = makeFolder(source);
    const started = await a.handle.relay.sendPaths([join(source, 'Holiday')], B_ID);
    assert.equal(started.ok, true, JSON.stringify(started));
    await until(() => a.handle.relay.transfers()[0]?.state === 'done', 15_000, 'A sees done');

    const folder = receivedFolder(b, 'Computer A');
    for (const [rel, bytes] of Object.entries(files)) assert.equal(sha(readFileSync(join(folder, rel))), sha(bytes), rel);
    assert.deepEqual(readdirSync(join(b.downloads, '.partial')), [], 'no partial data left');
    assert.deepEqual(b.notifier.notices, [{ title: 'MobiDeck', body: '3 files from Computer A' }]);

    // What the phone saw: offer → accept → progress (≥ 1 per MiB) → end → done, all routed.
    const types = router.log.map(([, m]) => m['type'] as string);
    assert.equal(types[0], 'xferOffer');
    assert.equal(types[1], 'xferAccept');
    assert.ok(types.filter((t) => t === 'xferProgress').length >= 4);
    assert.ok(types.includes('xferEnd'));
    assert.equal(types.at(-1), 'xferDone');
    assert.ok(router.forwardedBytes > 4 * MiB);
    const view = a.handle.relay.transfers()[0]!;
    assert.equal(view.direction, 'send');
    assert.equal(view.name, 'Holiday (3 files)');
    assert.equal(view.done, view.total);
    assert.equal(b.handle.relay.transfers()[0]!.direction, 'receive');
    assert.equal(b.handle.relay.transfers()[0]!.canReveal, true);
  });

  it('copies the clipboard text from A to B on the phone’s clipRequest (and on a key press)', async () => {
    a.clipboard.copyText('Copy here, paste there ✂️');
    router.sendTo(A_ID, { type: 'clipRequest', requestId: 'req-1', to: B_ID });
    await until(() => b.clipboard.written.length === 1, 5000, 'B’s clipboard');
    assert.deepEqual(b.clipboard.written, [{ kind: 'text', text: 'Copy here, paste there ✂️' }]);
    const offer = router.log.find(([, m]) => m['type'] === 'xferOffer')![1];
    assert.equal(offer['purpose'], 'clipboard');
    assert.equal(offer['requestId'], 'req-1');
    assert.deepEqual(offer['clip'], { kind: 'text' });
    assert.deepEqual(b.notifier.notices, [{ title: 'MobiDeck', body: 'Clipboard from Computer A: paste with ⌘V' }]);
    assert.deepEqual(readdirSync(b.home), [], 'clipboard data never touches B’s disk');

    // The deck key "send clipboard to the other computer".
    a.clipboard.copyText('second');
    router.sendTo(A_ID, { type: 'press', keyId: 'send-clip', requestId: 'p1' });
    const result = await router.next(A_ID, 'pressResult');
    assert.equal(result['ok'], true, JSON.stringify(result));
    await until(() => b.clipboard.written.length === 2, 5000, 'second clipboard');
    assert.deepEqual(b.clipboard.written[1], { kind: 'text', text: 'second' });

    // An empty clipboard: the phone gets xferCancel EMPTY_CLIPBOARD with its requestId.
    a.clipboard.content = { kind: 'empty' };
    router.sendTo(A_ID, { type: 'clipRequest', requestId: 'req-2', to: B_ID });
    await until(() => router.log.some(([, m]) => m['type'] === 'xferCancel' && m['requestId'] === 'req-2'), 5000, 'cancel');
    assert.equal(router.log.find(([, m]) => m['requestId'] === 'req-2')![1]['reason'], 'EMPTY_CLIPBOARD');
  });

  it('receiving turned off on B → DISABLED reaches A', async () => {
    b.handle.setSettings({ ...b.handle.settings(), relay: { receiveFiles: false, receiveClipboard: true } });
    const source = tempDir('mobideck-e2e-src-');
    writeFileSync(join(source, 'x.txt'), 'x');
    await a.handle.relay.sendPaths([join(source, 'x.txt')], B_ID);
    await until(() => a.handle.relay.transfers()[0]?.state === 'failed', 5000, 'A sees the refusal');
    assert.match(a.handle.relay.transfers()[0]!.status, /turned off/);
  });

  it('resumes after the phone drops both connections mid-transfer', async () => {
    const source = tempDir('mobideck-e2e-src-');
    const files = makeFolder(source);
    let killed = false;
    router.onChunk = (bytes) => {
      if (!killed && bytes >= 2 * MiB) {
        killed = true;
        router.kill();
      }
    };
    await a.handle.relay.sendPaths([join(source, 'Holiday')], B_ID);
    await until(() => killed, 10_000, 'the kill');
    await until(() => a.handle.relay.transfers()[0]?.state === 'paused' && b.handle.relay.transfers()[0]?.state === 'paused', 5000, 'both paused');
    const heldBefore = b.handle.relay.transfers()[0]!.done;
    assert.ok(heldBefore > 0, 'B holds partial data');

    router.onChunk = undefined;
    const acceptsBefore = router.log.filter(([, m]) => m['type'] === 'xferAccept').length;
    await router.reconnect();
    await until(() => a.handle.relay.transfers()[0]?.state === 'done', 15_000, 'resumed transfer done');

    const accepts = router.log.filter(([, m]) => m['type'] === 'xferAccept').map(([, m]) => m);
    assert.equal(accepts.length, acceptsBefore + 1, 'one new xferAccept after the reconnect');
    const resume = accepts.at(-1)!['resume'] as Array<{ index: number; offset: number }>;
    assert.ok(resume.reduce((s, r) => s + r.offset, 0) > 0, `resumed from held offsets: ${JSON.stringify(resume)}`);
    const folder = receivedFolder(b, 'Computer A');
    for (const [rel, bytes] of Object.entries(files)) assert.equal(sha(readFileSync(join(folder, rel))), sha(bytes), rel);
    assert.equal(b.handle.relay.transfers()[0]!.state, 'done');
  });

  it('cancel from the sender reaches the receiver, which deletes its partial data', async () => {
    const source = tempDir('mobideck-e2e-src-');
    makeFolder(source);
    let id: string | undefined;
    router.onChunk = (bytes) => {
      if (bytes >= MiB && id && a.handle.relay.cancel(id)) router.onChunk = undefined;
    };
    const started = await a.handle.relay.sendPaths([join(source, 'Holiday')], B_ID);
    id = started.ok ? started.id : undefined;
    await until(() => b.handle.relay.transfers()[0]?.state === 'cancelled', 10_000, 'B cancelled');
    await until(() => readdirSync(join(b.downloads, '.partial')).length === 0, 5000, 'partials deleted');
    assert.equal(a.handle.relay.transfers()[0]!.state, 'cancelled');
  });
});
