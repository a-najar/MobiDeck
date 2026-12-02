// v1.6 relay in the WebSocket server: feature negotiation (both sides), binary dispatch
// (MDX1 → transfers, FF D8 → camera, anything else dropped) and frame size limits.
// Ephemeral ports, temp dirs, fake clipboard; the relay never touches ~/Downloads.

import { describe, it, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { startServer } from './server.ts';
import type { CompanionServer, Logger } from './server.ts';
import { PairingService } from './pairing.ts';
import { createFileDeviceStore } from './device-store.ts';
import { validateProfileConfig } from './config.ts';
import type { ProfileConfig } from './config.ts';
import { createRelayService } from './relay/service.ts';
import type { RelayService } from './relay/service.ts';
import { encodeChunk } from './relay/codec.ts';
import { TestClient as Client } from './testing/ws-client.ts';
import type { Msg } from './testing/ws-client.ts';
import { FakeRelayClipboard, until } from './testing/relay-fakes.ts';

const silent: Logger = { info() {}, warn() {}, error() {} };
const PHONE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const SELF = 'b1d0c0de-0000-4000-8000-000000000001';
const PEER = { id: 'b1d0c0de-0000-4000-8000-000000000002', name: 'Other PC' };
const XFER = '0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b';

function profile(): ProfileConfig {
  const r = validateProfileConfig({
    name: 'Relay',
    columns: 2,
    rows: 1,
    pages: [{ id: 'main', name: 'Main', keys: [
      { id: 'clip', slot: 0, label: 'Clip', action: { type: 'sendClipboard', to: 'other' } },
      { id: 'files', slot: 1, label: 'Files', action: { type: 'sendFiles', to: 'other' } },
    ] }],
  });
  assert.ok(r.ok);
  return r.config;
}

async function quiet(client: Client, ms = 200): Promise<boolean> {
  try {
    await client.next(ms);
    return false;
  } catch {
    return true;
  }
}

describe('companion server v1.6 relay', () => {
  let dir: string;
  let pairing: PairingService;
  let relay: RelayService;
  let server: CompanionServer;
  let clipboard: FakeRelayClipboard;
  const clients: Client[] = [];

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-srv-relay-'));
    pairing = new PairingService({ store: createFileDeviceStore(dir) });
    clipboard = new FakeRelayClipboard();
    relay = createRelayService({ selfId: SELF, platform: 'mac', logger: silent, clipboard, settings: () => ({ receiveFiles: true, receiveClipboard: true, downloadDir: join(dir, 'dl') }) });
    server = await startServer({ port: 0, host: '127.0.0.1', identity: { serverId: SELF, serverName: 'Test Mac' }, pairing, config: profile(), platform: 'mac', executor: { run: async () => ({ ok: true }) }, logger: silent, relay });
  });

  afterEach(async () => {
    for (const c of clients.splice(0)) c.ws.terminate();
    await server.close();
    relay.close();
    rmSync(dir, { recursive: true, force: true });
  });

  const connect = async (features: string[]): Promise<{ client: Client; welcome: Msg }> => {
    const client = new Client(server.port);
    clients.push(client);
    await client.opened;
    client.send({ type: 'pair', v: 1, deviceId: PHONE, deviceName: 'Pixel', code: pairing.code, features });
    const welcome = await client.next();
    assert.equal(welcome['type'], 'welcome');
    assert.equal((await client.next())['type'], 'layout');
    return { client, welcome };
  };

  it('advertises relay; a phone with relay becomes a route (peers, key presses)', async () => {
    const { client, welcome } = await connect(['relay']);
    assert.deepEqual(welcome['features'], ['gestures', 'relay']);
    client.send({ type: 'peers', peers: [PEER] });
    await until(() => relay.peers().length === 1, 2000, 'peers');
    clipboard.copyText('hello');
    client.send({ type: 'press', keyId: 'clip', requestId: 'r1' });
    const offer = await client.next();
    assert.equal(offer['type'], 'xferOffer');
    assert.equal(offer['to'], PEER.id);
    assert.equal(offer['purpose'], 'clipboard');
    assert.deepEqual(await client.next(), { type: 'pressResult', requestId: 'r1', keyId: 'clip', ok: true, message: 'Sending the clipboard to Other PC' });
    // The server has no picker (the CLI): sendFiles keys say so.
    client.send({ type: 'press', keyId: 'files', requestId: 'r2' });
    const files = await client.next();
    assert.equal(files['ok'], false);
    assert.match(files['message'], /needs the MobiDeck app/);
    // The phone goes away: its peers are forgotten.
    client.ws.terminate();
    await until(() => relay.peers().length === 0, 2000, 'peers forgotten');
  });

  it('a phone without relay in its features gets FEATURE_DISABLED for relay messages', async () => {
    const { client } = await connect([]);
    client.send({ type: 'peers', peers: [PEER] });
    const error = await client.next();
    assert.equal(error['code'], 'FEATURE_DISABLED');
    assert.match(error['message'], /relay/);
    assert.deepEqual(relay.peers(), []);
    client.send({ type: 'press', keyId: 'clip', requestId: 'r' });
    const result = await client.next();
    assert.equal(result['ok'], false);
    assert.match(result['message'], /No other computer/);
  });

  it('malformed relay messages are BAD_MESSAGE and the connection stays open', async () => {
    const { client } = await connect(['relay']);
    client.send({ type: 'xferProgress', id: XFER, received: -5 });
    assert.equal((await client.next())['code'], 'BAD_MESSAGE');
    client.send({ type: 'peers', peers: [PEER] });
    await until(() => relay.peers().length === 1);
  });

  it('binary: MDX1 for no active transfer and non-MDX1/non-JPEG frames are dropped silently; a full chunk fits', async () => {
    const { client } = await connect(['relay']);
    client.ws.send(encodeChunk(XFER, 0, 0, Buffer.alloc(256 * 1024, 1)));
    client.ws.send(Buffer.from('garbage frame'));
    client.ws.send(Buffer.from([0xff, 0xd8, 0xff])); // a JPEG, but this server has no camera
    assert.equal(await quiet(client), true);
    // Text frames are still held to 64 KiB.
    client.send({ type: 'peers', peers: [{ id: PEER.id, name: 'x'.repeat(70 * 1024) }] });
    assert.equal((await client.closed).code, 1009);
  });

  it('a binary frame over 256 KiB + 32 closes 1009 (no camera on this server)', async () => {
    const { client } = await connect(['relay']);
    client.ws.send(Buffer.concat([encodeChunk(XFER, 0, 0, Buffer.alloc(256 * 1024, 1)), Buffer.alloc(1)]));
    assert.equal((await client.closed).code, 1009);
  });

  it('a phone that receives: MDX1 frames go to the transfer, which completes', async () => {
    const { client } = await connect(['relay']);
    client.send({ type: 'xferOffer', id: XFER, from: PEER, purpose: 'files', files: [{ path: 'hi.txt', size: 2 }], total: 2 });
    assert.deepEqual(await client.next(), { type: 'xferAccept', id: XFER, resume: [{ index: 0, offset: 0 }] });
    client.ws.send(encodeChunk(XFER, 0, 0, Buffer.from('hi')));
    assert.deepEqual(await client.next(), { type: 'xferProgress', id: XFER, received: 2 });
    client.send({ type: 'xferEnd', id: XFER, sha256: ['8f434346648f6b96df89dda901c5176b10a6d83961dd3c1ac88b59b2dc327aa4'] });
    assert.deepEqual(await client.next(), { type: 'xferDone', id: XFER, ok: true, saved: 'hi.txt' });
  });
});

describe('companion server without relay', () => {
  it('does not advertise relay and keeps 64 KiB for every frame', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-srv-norelay-'));
    const pairing = new PairingService({ store: createFileDeviceStore(dir) });
    const server = await startServer({ port: 0, host: '127.0.0.1', identity: { serverId: SELF, serverName: 'T' }, pairing, config: profile(), platform: 'mac', executor: { run: async () => ({ ok: true }) }, logger: silent });
    const client = new Client(server.port);
    try {
      await client.opened;
      client.send({ type: 'pair', v: 1, deviceId: PHONE, deviceName: 'P', code: pairing.code, features: ['relay'] });
      assert.deepEqual((await client.next())['features'], ['gestures']);
      await client.next(); // layout
      client.send({ type: 'peers', peers: [] });
      assert.equal((await client.next())['code'], 'FEATURE_DISABLED');
      client.ws.send(Buffer.alloc(65 * 1024));
      assert.equal((await client.closed).code, 1009);
    } finally {
      client.ws.terminate();
      await server.close();
      rmSync(dir, { recursive: true, force: true });
    }
  });
});
