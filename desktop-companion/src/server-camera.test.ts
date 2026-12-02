// v1.5 camera end to end over real sockets: phone (WebSocket) → server → relay → a FAKE camera
// extension on an ephemeral 127.0.0.1 port. Nothing here binds 7710/7719, touches ~/.mobideck or
// uses a camera; the "JPEGs" are byte strings that start with FF D8.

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
import { createCameraRelay } from './camera/relay-client.ts';
import { createCameraService } from './camera/service.ts';
import type { CameraService } from './camera/service.ts';
import { TestClient as Client } from './testing/ws-client.ts';
import type { Msg } from './testing/ws-client.ts';
import { FakeCameraExtension } from './testing/fake-camera-extension.ts';

const silent: Logger = { info() {}, warn() {}, error() {} };
const PHONE_A = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const PHONE_B = '7a0b1c2d-3e4f-4a5b-8c6d-7e8f9a0b1c2d';
const CAMERA_CLIENT = ['keyState', 'camera'];

function profile(): ProfileConfig {
  const r = validateProfileConfig({
    name: 'Cam',
    columns: 1,
    rows: 1,
    pages: [{ id: 'main', name: 'Main', keys: [{ id: 'k', slot: 0, label: 'K', action: { type: 'text', text: 'k' } }] }],
  });
  assert.ok(r.ok);
  return r.config;
}

const jpeg = (size: number, fill = 1): Buffer => {
  const b = Buffer.alloc(size, fill);
  b[0] = 0xff;
  b[1] = 0xd8;
  return b;
};

/** Resolves with the next message of `type`, skipping others. */
async function nextOf(client: Client, type: string, timeoutMs = 2000): Promise<Msg> {
  for (;;) {
    const m = await client.next(timeoutMs);
    if (m['type'] === type) return m;
  }
}

/** True when nothing arrives within `ms`. */
async function quiet(client: Client, ms = 200): Promise<boolean> {
  try {
    await client.next(ms);
    return false;
  } catch {
    return true;
  }
}

describe('companion server v1.5 camera', () => {
  let dir: string;
  let pairing: PairingService;
  let ext: FakeCameraExtension;
  let camera: CameraService;
  let server: CompanionServer;
  const clients: Client[] = [];

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-camera-'));
    pairing = new PairingService({ store: createFileDeviceStore(dir) });
    ext = new FakeCameraExtension();
    const port = await ext.listen(0);
    const relay = createCameraRelay({ logger: silent, port });
    camera = createCameraService(relay);
    relay.start();
    await ext.until(() => ext.controls().length >= 2); // hello + source:null
    server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000001', serverName: 'Test Mac' },
      pairing,
      config: profile(),
      platform: 'mac',
      executor: { run: async () => ({ ok: true }) },
      logger: silent,
      camera,
    });
  });

  afterEach(async () => {
    for (const c of clients.splice(0)) c.ws.terminate();
    await server.close();
    camera.close();
    await ext.close();
    rmSync(dir, { recursive: true, force: true });
  });

  /** Pairs a phone; a camera-capable one also gets (and here consumes) the current cameraDemand. */
  const connect = async (deviceId: string, deviceName: string, features: string[] = CAMERA_CLIENT): Promise<{ client: Client; welcome: Msg; demand?: Msg }> => {
    const client = new Client(server.port);
    clients.push(client);
    await client.opened;
    client.send({ type: 'pair', v: 1, deviceId, deviceName, code: pairing.code, features });
    const welcome = await client.next();
    assert.equal(welcome['type'], 'welcome');
    assert.equal((await client.next())['type'], 'layout');
    if (!features.includes('camera')) return { client, welcome };
    const demand = await client.next();
    assert.equal(demand['type'], 'cameraDemand');
    return { client, welcome, demand };
  };

  const demandOn = async (...phones: Client[]): Promise<void> => {
    ext.sendDemand({ want: true, width: 1280, height: 720, fps: 30 });
    for (const phone of phones) assert.equal((await nextOf(phone, 'cameraDemand'))['want'], true);
  };

  const startStreaming = async (client: Client, facing: 'front' | 'back' = 'back'): Promise<void> => {
    client.send({ type: 'cameraStatus', streaming: true, facing });
    await ext.until(() => camera.status().streaming !== null && camera.status().streaming?.facing === facing);
  };

  it('advertises camera and tells camera-capable phones the demand on connect (and only them)', async () => {
    const { client, welcome, demand } = await connect(PHONE_A, 'Pixel 9');
    assert.deepEqual(welcome['features'], ['gestures', 'camera']);
    assert.deepEqual(demand, { type: 'cameraDemand', want: false, width: 1280, height: 720, fps: 30 });

    const { client: old } = await connect(PHONE_B, 'Old phone', ['keyState']);
    ext.sendDemand({ want: true, width: 1920, height: 1080, fps: 24 });
    assert.deepEqual(await nextOf(client, 'cameraDemand'), { type: 'cameraDemand', want: true, width: 1920, height: 1080, fps: 24 });
    assert.equal(await quiet(old), true);
  });

  it('forwards the streaming phone\'s JPEGs byte-for-byte and names it as the source', async () => {
    const { client } = await connect(PHONE_A, 'Pixel 9');
    await demandOn(client);
    await startStreaming(client);
    await ext.until(() => ext.controls().some((c) => c['source'] === 'Pixel 9'));
    const frames = [jpeg(1000, 3), jpeg(200_000, 4), jpeg(1024 * 1024, 5)]; // 1 MiB exactly is allowed
    for (const frame of frames) client.ws.send(frame);
    await ext.until(() => ext.jpegs().length === 3);
    assert.ok(ext.jpegs().every((got, i) => got.equals(frames[i]!)));
    assert.deepEqual(camera.status().streaming, { deviceName: 'Pixel 9', facing: 'back' });
    assert.equal(await quiet(client), true); // no error for good frames

    client.send({ type: 'cameraStatus', streaming: false, facing: 'back' });
    await ext.until(() => ext.controls().at(-1)?.['source'] === null);
    client.ws.send(jpeg(100));
    assert.equal(await quiet(client), true);
    assert.equal(ext.jpegs().length, 3);
  });

  it('drops frames silently before cameraStatus and while no Mac app wants the camera', async () => {
    const { client } = await connect(PHONE_A, 'Pixel 9');
    client.ws.send(jpeg(100)); // not streaming
    await startStreaming(client);
    client.ws.send(jpeg(100)); // streaming, but demand.want is false
    assert.equal(await quiet(client), true);
    assert.equal(ext.jpegs().length, 0);
  });

  it('drops oversized frames with at most one error per second; excess fps and (v1.6) non-JPEG silently', async () => {
    const { client } = await connect(PHONE_A, 'Pixel 9');
    await demandOn(client);
    await startStreaming(client);

    client.ws.send(jpeg(1024 * 1024 + 1));
    client.ws.send(jpeg(1024 * 1024 + 10));
    const error = await nextOf(client, 'error');
    assert.equal(error['code'], 'BAD_MESSAGE');
    assert.match(error['message'], /at most 1048576 bytes/);
    assert.equal(await quiet(client), true); // the second oversized frame: no second error within 1 s

    for (let i = 0; i < 40; i++) client.ws.send(jpeg(64, i));
    await ext.until(() => ext.jpegs().length >= 30);
    assert.equal(await quiet(client, 300), true);
    assert.equal(ext.jpegs().length, 30); // > 30 fps dropped, no error

    await new Promise((r) => setTimeout(r, 1100));
    // v1.6 binary dispatch: neither MDX1 nor FF D8 → dropped without an error.
    client.ws.send(Buffer.from('not a jpeg'));
    assert.equal(await quiet(client, 300), true);
    assert.equal(ext.jpegs().length, 30);
  });

  it('lets only one phone stream: the latest wins, the other is told want:false, and gets it back later', async () => {
    const { client: a } = await connect(PHONE_A, 'Phone A');
    const { client: b } = await connect(PHONE_B, 'Phone B');
    await demandOn(a, b);

    await startStreaming(a);
    assert.equal((await nextOf(b, 'cameraDemand'))['want'], false);
    await startStreaming(b, 'front');
    assert.equal((await nextOf(a, 'cameraDemand'))['want'], false);
    assert.equal((await nextOf(b, 'cameraDemand'))['want'], true);
    assert.deepEqual(camera.status().streaming, { deviceName: 'Phone B', facing: 'front' });

    a.ws.send(jpeg(10, 0xaa)); // A is no longer the streamer: dropped silently
    b.ws.send(jpeg(10, 0xbb));
    await ext.until(() => ext.jpegs().length === 1);
    assert.equal(ext.jpegs()[0]![2], 0xbb);

    b.ws.terminate(); // B goes away: A may stream again
    assert.equal((await nextOf(a, 'cameraDemand'))['want'], true);
    assert.equal(camera.status().streaming, null);
  });

  it('keeps the text limit at 64 KiB (1009) and closes 4001 on binary before authentication', async () => {
    const { client } = await connect(PHONE_A, 'Pixel 9');
    client.send({ type: 'press', keyId: 'k', requestId: 'x'.repeat(70 * 1024) });
    assert.equal((await client.closed).code, 1009);

    const stranger = new Client(server.port);
    clients.push(stranger);
    await stranger.opened;
    stranger.ws.send(jpeg(100));
    assert.equal((await stranger.next())['code'], 'BAD_MESSAGE');
    assert.equal((await stranger.closed).code, 4001);
  });

  it('cameraStatus is validated and needs the camera feature', async () => {
    const { client } = await connect(PHONE_A, 'Pixel 9');
    client.send({ type: 'cameraStatus', streaming: 'yes', facing: 'back' });
    assert.equal((await nextOf(client, 'error'))['code'], 'BAD_MESSAGE');
    client.send({ type: 'cameraStatus', streaming: true, facing: 'side' });
    assert.equal((await nextOf(client, 'error'))['code'], 'BAD_MESSAGE');

    await demandOn(client);
    await startStreaming(client);
    server.setFeatures(['gestures']); // e.g. a future switch turns the camera off: the stream ends
    assert.deepEqual((await nextOf(client, 'features'))['features'], ['gestures']);
    assert.equal(camera.status().streaming, null);
    client.send({ type: 'cameraStatus', streaming: true, facing: 'back' });
    assert.equal((await nextOf(client, 'error'))['code'], 'FEATURE_DISABLED');
    client.ws.send(jpeg(100));
    assert.equal(await quiet(client), true);
    assert.equal(ext.jpegs().length, 0);

    server.setFeatures(['gestures', 'camera']);
    await nextOf(client, 'features');
    assert.equal((await nextOf(client, 'cameraDemand'))['want'], true);
  });

  it('local consumers (Webcam window, stream viewers) are demand too; frames reach them but not the idle extension', async () => {
    const { client } = await connect(PHONE_A, 'Pixel 9');
    const local: Buffer[] = [];
    camera.subscribeFrames((f) => local.push(f));
    const closeWindow = camera.addLocalConsumer('window');
    assert.deepEqual(await nextOf(client, 'cameraDemand'), { type: 'cameraDemand', want: true, width: 1280, height: 720, fps: 30 });
    await startStreaming(client);
    const frame = jpeg(4000, 6);
    client.ws.send(frame);
    await ext.until(() => local.length === 1);
    assert.ok(local[0]!.equals(frame));
    assert.equal(ext.jpegs().length, 0, 'the extension did not ask, so it gets nothing');
    // The extension asks with its own format: it wins, and now gets the frames too.
    ext.sendDemand({ want: true, width: 1920, height: 1080, fps: 24 });
    assert.deepEqual(await nextOf(client, 'cameraDemand'), { type: 'cameraDemand', want: true, width: 1920, height: 1080, fps: 24 });
    client.ws.send(frame);
    await ext.until(() => ext.jpegs().length === 1 && local.length === 2);
    ext.sendDemand({ want: false, width: 1920, height: 1080, fps: 24 });
    assert.deepEqual(await nextOf(client, 'cameraDemand'), { type: 'cameraDemand', want: true, width: 1280, height: 720, fps: 30 });
    closeWindow();
    assert.equal((await nextOf(client, 'cameraDemand'))['want'], false);
  });

  it('tells phones want:false when the extension goes away', async () => {
    const { client } = await connect(PHONE_A, 'Pixel 9');
    await demandOn(client);
    await ext.close();
    assert.equal((await nextOf(client, 'cameraDemand'))['want'], false);
    assert.equal(camera.status().extensionConnected, false);
  });
});

describe('companion server without the camera relay', () => {
  it('does not advertise camera and drops binary frames (v1.6: silently)', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-nocam-'));
    const pairing = new PairingService({ store: createFileDeviceStore(dir) });
    const server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000001', serverName: 'Test PC' },
      pairing,
      config: profile(),
      platform: 'windows',
      executor: { run: async () => ({ ok: true }) },
      logger: silent,
    });
    const client = new Client(server.port);
    try {
      await client.opened;
      client.send({ type: 'pair', v: 1, deviceId: PHONE_A, deviceName: 'Pixel 9', code: pairing.code, features: CAMERA_CLIENT });
      assert.deepEqual((await client.next())['features'], ['gestures']);
      await client.next(); // layout
      assert.equal(await quiet(client), true); // no cameraDemand
      client.send({ type: 'cameraStatus', streaming: true, facing: 'back' });
      assert.equal((await client.next())['code'], 'FEATURE_DISABLED');
      client.ws.send(jpeg(100));
      assert.equal(await quiet(client), true);
    } finally {
      client.ws.terminate();
      await server.close();
      rmSync(dir, { recursive: true, force: true });
    }
  });
});
