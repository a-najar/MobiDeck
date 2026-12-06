// The companion → camera extension link against a fake extension on an ephemeral 127.0.0.1 port.
// Reconnect timing runs on a manual clock. Never touches port 7719 or the Mac's camera.

import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { createConnection, createServer } from 'node:net';
import type { AddressInfo } from 'node:net';
import { cameraRelayPortFromEnv, createCameraRelay, reconnectDelayMs } from './relay-client.ts';
import type { CameraRelayClient } from './relay-client.ts';
import { RelayFrameType, encodeRelayFrame } from './relay-framing.ts';
import { FakeCameraExtension, FakeTimers } from '../testing/fake-camera-extension.ts';

const silent = { info() {}, warn() {}, error() {} };
const relays: CameraRelayClient[] = [];
const extensions: FakeCameraExtension[] = [];

afterEach(async () => {
  for (const r of relays.splice(0)) r.close();
  for (const e of extensions.splice(0)) await e.close();
});

async function extension(port = 0): Promise<{ ext: FakeCameraExtension; port: number }> {
  const ext = new FakeCameraExtension();
  extensions.push(ext);
  return { ext, port: await ext.listen(port) };
}

/** A port nothing listens on (bound once, then released). */
async function freePort(): Promise<number> {
  const server = createServer();
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address() as AddressInfo;
  await new Promise<void>((resolve) => server.close(() => resolve()));
  return port;
}

function relay(port: number, timers = new FakeTimers()): { relay: CameraRelayClient; attempts: number[]; timers: FakeTimers } {
  const attempts: number[] = [];
  const r = createCameraRelay({
    logger: silent,
    port,
    timers: timers.timers,
    connect: (p, host) => {
      assert.equal(host, '127.0.0.1'); // loopback only, never anything else
      attempts.push(p);
      return createConnection({ port: p, host });
    },
  });
  relays.push(r);
  return { relay: r, attempts, timers };
}

const nextChange = (r: CameraRelayClient): Promise<void> =>
  new Promise((resolve) => {
    const off = r.subscribe(() => {
      off();
      resolve();
    });
  });

describe('camera relay client', () => {
  it('defaults to port 7719 and lets MOBIDECK_CAMERA_PORT override it', () => {
    assert.equal(cameraRelayPortFromEnv({}), 7719);
    assert.equal(cameraRelayPortFromEnv({ MOBIDECK_CAMERA_PORT: '7741' }), 7741);
    assert.equal(cameraRelayPortFromEnv({ MOBIDECK_CAMERA_PORT: 'nope' }), 7719);
  });

  it('backs off 1 s, 2 s, 4 s, 8 s, then 10 s forever', () => {
    assert.deepEqual([0, 1, 2, 3, 4, 5, 30].map((n) => reconnectDelayMs(n)), [1000, 2000, 4000, 8000, 10000, 10000, 10000]);
  });

  it('sends the hello first, then the source; reports demand; forwards frames byte-for-byte', async () => {
    const { ext, port } = await extension();
    const { relay: r } = relay(port);
    const connected = nextChange(r);
    r.start();
    await connected;
    assert.equal(r.connected, true);
    assert.deepEqual(r.demand(), { want: false, width: 1280, height: 720, fps: 30 });
    await ext.until(() => ext.controls().length >= 2);
    assert.deepEqual(ext.controls(), [{ hello: 'mobideck', v: 1 }, { source: null }]);

    const demanded = nextChange(r);
    ext.sendDemand({ want: true, width: 1920, height: 1080, fps: 30 });
    await demanded;
    assert.deepEqual(r.demand(), { want: true, width: 1920, height: 1080, fps: 30 });

    r.setSource('Pixel 9');
    r.setSource('Pixel 9'); // unchanged: not re-sent
    const jpeg = Buffer.concat([Buffer.from([0xff, 0xd8]), Buffer.alloc(300_000, 7), Buffer.from([0xff, 0xd9])]);
    assert.equal(r.sendFrame(jpeg), true);
    await ext.until(() => ext.jpegs().length === 1);
    assert.ok(ext.jpegs()[0]!.equals(jpeg));
    r.setSource(null);
    await ext.until(() => ext.controls().length === 4);
    assert.deepEqual(ext.controls().slice(2), [{ source: 'Pixel 9' }, { source: null }]);
  });

  it('drops frames instead of queueing more than ~2 MiB when the extension does not read', async () => {
    // A server that accepts and never reads: the kernel buffers fill, then the socket queue.
    const sockets: import('node:net').Socket[] = [];
    const server = createServer((s) => {
      s.pause();
      sockets.push(s);
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const { port } = server.address() as AddressInfo;
    const { relay: r } = relay(port);
    const connected = nextChange(r);
    r.start();
    await connected;
    const frame = Buffer.alloc(1024 * 1024, 1);
    let sent = 0;
    let dropped = 0;
    for (let i = 0; i < 64; i++) (r.sendFrame(frame) ? sent++ : dropped++);
    assert.ok(dropped > 0, 'some frames must be dropped');
    assert.ok(sent <= 3, `at most ~2 MiB is queued (sent ${sent})`);
    r.close();
    for (const s of sockets) s.destroy();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it('reconnects with back-off while the extension is away, resets the demand, and re-sends the source', async () => {
    const port = await freePort();
    const { relay: r, attempts, timers } = relay(port);
    r.setSource('Pixel 9');
    r.start();
    // Each refused attempt schedules the next one with a longer delay (manual clock).
    const waitForTimer = async (ms: number): Promise<void> => {
      for (let i = 0; i < 200 && timers.pendingDelays().length === 0; i++) await new Promise((res) => setTimeout(res, 5));
      assert.deepEqual(timers.pendingDelays(), [ms]);
    };
    for (const ms of [1000, 2000, 4000, 8000, 10000, 10000]) {
      await waitForTimer(ms);
      timers.advance(ms);
    }
    // The 7th attempt must have been refused (its retry is scheduled) before the extension starts
    // listening; otherwise that in-flight attempt could connect and no retry would ever be scheduled.
    await waitForTimer(10000);
    assert.equal(attempts.length, 7);
    assert.equal(r.connected, false);

    // The extension comes up: the next attempt connects and the back-off resets.
    const { ext } = await extension(port);
    const connected = nextChange(r);
    timers.advance(10000);
    await connected;
    await ext.until(() => ext.controls().length >= 2);
    assert.deepEqual(ext.controls(), [{ hello: 'mobideck', v: 1 }, { source: 'Pixel 9' }]);

    const demanded = nextChange(r);
    ext.sendDemand({ want: true });
    await demanded;
    const lost = nextChange(r);
    ext.dropConnections();
    await lost;
    assert.equal(r.connected, false);
    assert.equal(r.demand().want, false); // nobody can be using a camera we aren't connected to
    await waitForTimer(1000);
  });

  it('closes the connection when the extension announces an oversized payload', async () => {
    const { ext, port } = await extension();
    const { relay: r, timers } = relay(port);
    const connected = nextChange(r);
    r.start();
    await connected;
    await ext.until(() => ext.controls().length >= 2); // the extension has accepted the connection
    const header = Buffer.alloc(5);
    header.writeUInt8(RelayFrameType.DEMAND, 0);
    header.writeUInt32BE(2 * 1024 * 1024 + 1, 1);
    const lost = nextChange(r);
    ext.sendRaw(header);
    await lost;
    assert.equal(r.connected, false);
    assert.deepEqual(timers.pendingDelays(), [1000]);
  });

  it('ignores unknown frame types and malformed demand', async () => {
    const { ext, port } = await extension();
    const { relay: r } = relay(port);
    const connected = nextChange(r);
    r.start();
    await connected;
    await ext.until(() => ext.controls().length >= 2); // the extension has accepted the connection
    ext.sendRaw(encodeRelayFrame(0x55, Buffer.from('?')));
    ext.sendRaw(encodeRelayFrame(RelayFrameType.DEMAND, Buffer.from('{"width":1}')));
    const demanded = nextChange(r);
    ext.sendDemand({ want: true, fps: 15 });
    await demanded;
    assert.deepEqual(r.demand(), { want: true, width: 1280, height: 720, fps: 15 });
    assert.equal(r.connected, true);
  });

  it('close() stops reconnecting and never sends frames afterwards', async () => {
    const port = await freePort();
    const { relay: r, timers, attempts } = relay(port);
    r.start();
    for (let i = 0; i < 200 && timers.pendingDelays().length === 0; i++) await new Promise((res) => setTimeout(res, 5));
    r.close();
    assert.deepEqual(timers.pendingDelays(), []);
    timers.advance(60_000);
    assert.equal(attempts.length, 1);
    assert.equal(r.sendFrame(Buffer.from([0xff, 0xd8])), false);
  });
});
