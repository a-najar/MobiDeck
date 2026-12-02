import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createRelayService } from './service.ts';
import type { RelayService } from './service.ts';
import { encodeChunk } from './codec.ts';
import { FakeLink, FakeNotifier, FakeRelayClipboard, until } from '../testing/relay-fakes.ts';
import { manualTimers } from '../testing/clipboard-fakes.ts';

const SELF = 'a0000000-0000-4000-8000-00000000000a';
const B = { id: 'b0000000-0000-4000-8000-00000000000b', name: 'B' };
const C = { id: 'c0000000-0000-4000-8000-00000000000c', name: 'C' };
const ID = '0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b';
const silent = { info() {}, warn() {}, error() {} };

const dirs: string[] = [];
afterEach(() => {
  for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
});

function setup(options: { pickFiles?: () => Promise<string[] | undefined>; clipboard?: FakeRelayClipboard } = {}): { relay: RelayService; link: FakeLink; clipboard: FakeRelayClipboard; dir: string; notifier: FakeNotifier } {
  const dir = mkdtempSync(join(tmpdir(), 'mobideck-relay-svc-'));
  dirs.push(dir);
  const clipboard = options.clipboard ?? new FakeRelayClipboard();
  const notifier = new FakeNotifier();
  let n = 0;
  const relay = createRelayService({
    selfId: SELF,
    platform: 'mac',
    logger: silent,
    settings: () => ({ receiveFiles: true, receiveClipboard: true, downloadDir: join(dir, 'dl') }),
    clipboard,
    notify: notifier.notify,
    setTimer: manualTimers().setTimer,
    randomId: () => `0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a${String(n++).padStart(2, '0')}`,
    ...(options.pickFiles ? { pickFiles: options.pickFiles } : {}),
  });
  const link = new FakeLink();
  relay.attach(link);
  return { relay, link, clipboard, dir, notifier };
}

describe('relay service', () => {
  it('"other" needs exactly one peer; a named peer must be connected; never this computer', async () => {
    const { relay, link, clipboard } = setup();
    clipboard.copyText('hi');
    assert.match((await relay.runAction({ type: 'sendClipboard', to: 'other' }, link) as { message: string }).message, /No other computer/);
    relay.onMessage(link, { type: 'peers', peers: [B, C, { id: SELF, name: 'me' }] });
    assert.deepEqual(relay.peers(), [B, C], 'this computer is never its own peer');
    assert.match((await relay.runAction({ type: 'sendClipboard', to: 'other' }, link) as { message: string }).message, /several computers/);
    assert.match((await relay.runAction({ type: 'sendClipboard', to: 'd0000000-0000-4000-8000-00000000000d' }, link) as { message: string }).message, /not connected/);
    assert.match((await relay.runAction({ type: 'sendClipboard', to: SELF }, link) as { message: string }).message, /this computer/);
    const ok = await relay.runAction({ type: 'sendClipboard', to: C.id }, link);
    assert.deepEqual(ok, { ok: true, message: 'Sending the clipboard to C', id: ok.ok ? ok.id : '' });
    assert.equal(link.last('xferOffer')?.to, C.id);
    relay.onMessage(link, { type: 'peers', peers: [B] });
    assert.equal((await relay.runAction({ type: 'sendClipboard', to: 'other' }, link)).ok, true);
  });

  it('sendFiles: the CLI answers that it needs the app; the app opens the picker and answers at once', async () => {
    const cli = setup();
    cli.relay.onMessage(cli.link, { type: 'peers', peers: [B] });
    assert.deepEqual(await cli.relay.runAction({ type: 'sendFiles', to: 'other' }, cli.link), { ok: false, message: 'Sending files needs the MobiDeck app on this computer.' });

    let picks = 0;
    let file = '';
    const app = setup({
      pickFiles: async () => {
        picks++;
        return [file];
      },
    });
    file = join(app.dir, 'a.txt');
    writeFileSync(file, 'abc');
    app.relay.onMessage(app.link, { type: 'peers', peers: [B] });
    const outcome = await app.relay.runAction({ type: 'sendFiles', to: 'other' }, app.link);
    assert.deepEqual(outcome, { ok: true, message: 'Choose what to send to B on the computer' });
    await until(() => app.link.last('xferOffer') !== undefined);
    assert.equal(picks, 1);
    assert.deepEqual(app.link.last('xferOffer')?.files, [{ path: 'a.txt', size: 3 }]);
  });

  it('clipRequest failures answer xferCancel with the requestId; images from a text-only clipboard are UNSUPPORTED', async () => {
    const { relay, link, clipboard } = setup({ clipboard: new FakeRelayClipboard({ images: false }) });
    relay.onMessage(link, { type: 'peers', peers: [B] });
    relay.onMessage(link, { type: 'clipRequest', requestId: 'r1', to: B.id });
    await until(() => link.last('xferCancel') !== undefined);
    assert.deepEqual({ ...link.last('xferCancel'), id: 'x' }, { type: 'xferCancel', id: 'x', reason: 'EMPTY_CLIPBOARD', requestId: 'r1' });
    clipboard.content = { kind: 'unsupported' };
    relay.onMessage(link, { type: 'clipRequest', requestId: 'r2', to: B.id });
    await until(() => link.last('xferCancel')?.requestId === 'r2');
    assert.equal(link.last('xferCancel')?.reason, 'UNSUPPORTED');
  });

  it('an xferAccept for an unknown transfer is answered with xferCancel ERROR', async () => {
    const { relay, link } = setup();
    relay.onMessage(link, { type: 'xferAccept', id: ID, resume: [] });
    assert.deepEqual(link.last('xferCancel'), { type: 'xferCancel', id: ID, reason: 'ERROR' });
  });

  it('binary frames for unknown or finished transfers are dropped; a broken frame of an active one cancels it', async () => {
    const { relay, link } = setup();
    relay.onBinary(link, encodeChunk(ID, 0, 0, Buffer.from('x')));
    assert.equal(link.messages.length, 0);
    relay.onMessage(link, { type: 'xferOffer', id: ID, from: B, purpose: 'files', files: [{ path: 'a', size: 2 }], total: 2 });
    await until(() => link.last('xferAccept') !== undefined);
    const header = encodeChunk(ID, 0, 0, Buffer.from('x')).subarray(0, 32);
    relay.onBinary(link, Buffer.from(header)); // no payload
    await until(() => link.last('xferCancel') !== undefined);
    assert.equal(relay.transfers()[0]!.state, 'cancelled');
  });

  it('a duplicate offer while receiving re-accepts; after done it repeats xferDone', async () => {
    const { relay, link } = setup();
    const offer = { type: 'xferOffer' as const, id: ID, from: B, purpose: 'files' as const, files: [{ path: 'a.txt', size: 2 }], total: 2 };
    relay.onMessage(link, offer);
    await until(() => link.ofType('xferAccept').length === 1);
    const other = new FakeLink();
    relay.attach(other);
    relay.onMessage(other, offer);
    await until(() => other.ofType('xferAccept').length === 1);
    relay.onBinary(other, encodeChunk(ID, 0, 0, Buffer.from('hi')));
    relay.onMessage(other, { type: 'xferEnd', id: ID, sha256: ['8f434346648f6b96df89dda901c5176b10a6d83961dd3c1ac88b59b2dc327aa4'] });
    await until(() => relay.transfers()[0]?.state === 'done');
    relay.onMessage(link, offer);
    assert.deepEqual(link.last('xferDone'), { type: 'xferDone', id: ID, ok: true, saved: 'a.txt' });
    // The same id with different files is an error, not a resume.
    relay.onMessage(link, { ...offer, files: [{ path: 'b.txt', size: 2 }] });
    assert.deepEqual(link.last('xferCancel'), { type: 'xferCancel', id: ID, reason: 'ERROR' });
  });

  it('messages from a link that is not attached are ignored; detach forgets its peers', () => {
    const { relay, link } = setup();
    const stranger = new FakeLink();
    relay.onMessage(stranger, { type: 'peers', peers: [B] });
    assert.deepEqual(relay.peers(), []);
    relay.onMessage(link, { type: 'peers', peers: [B] });
    relay.detach(link);
    assert.deepEqual(relay.peers(), []);
  });
});
