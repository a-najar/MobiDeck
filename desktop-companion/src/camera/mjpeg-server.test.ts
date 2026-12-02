// The loopback MJPEG stream for OBS, over real sockets on an EPHEMERAL 127.0.0.1 port (never
// 7720). The camera service runs with a fake relay; the "JPEGs" are byte strings starting FF D8.

import { describe, it, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { request } from 'node:http';
import type { IncomingMessage } from 'node:http';
import { connect } from 'node:net';
import type { Socket } from 'node:net';
import { createCameraService } from './service.ts';
import type { CameraService } from './service.ts';
import type { CameraRelayClient } from './relay-client.ts';
import { isLoopbackHost, startWebcamHttpServer } from './mjpeg-server.ts';
import type { WebcamHttpServer, WebcamHttpTimers } from './mjpeg-server.ts';
import type { Logger } from '../server.ts';

const silent: Logger = { info() {}, warn() {}, error() {} };

const jpeg = (size: number, fill = 1): Buffer => {
  const b = Buffer.alloc(size, fill);
  b[0] = 0xff;
  b[1] = 0xd8;
  return b;
};
const PLACEHOLDER = jpeg(64, 7);

/** A relay to an extension that is not running (as on a Mac without it). */
function idleRelay(): CameraRelayClient {
  return {
    connected: false,
    demand: () => ({ want: false, width: 1280, height: 720, fps: 30 }),
    subscribe: () => () => undefined,
    setSource() {},
    sendFrame: () => false,
    start() {},
    close() {},
  };
}

/** Manual interval: the test fires the placeholder tick. */
function manualTimers(): WebcamHttpTimers & { tick(): void } {
  const callbacks = new Set<() => void>();
  return {
    setInterval: (callback) => {
      callbacks.add(callback);
      return callback;
    },
    clearInterval: (handle) => void callbacks.delete(handle as () => void),
    tick: () => callbacks.forEach((c) => c()),
  };
}

/** Parses multipart/x-mixed-replace parts out of a response stream. */
class PartReader {
  private buffer = Buffer.alloc(0);
  readonly parts: Buffer[] = [];
  private waiters: Array<() => void> = [];
  private readonly boundary: string;
  constructor(stream: NodeJS.ReadableStream, boundary: string) {
    this.boundary = boundary;
    stream.on('data', (chunk: Buffer) => {
      this.buffer = Buffer.concat([this.buffer, chunk]);
      this.parse();
    });
  }
  private parse(): void {
    for (;;) {
      const headerEnd = this.buffer.indexOf('\r\n\r\n');
      if (headerEnd < 0) return;
      const head = this.buffer.subarray(0, headerEnd).toString('latin1');
      const lines = head.split('\r\n');
      assert.equal(lines[0], `--${this.boundary}`, 'each part starts with the boundary');
      assert.ok(lines.includes('Content-Type: image/jpeg'), head);
      const length = Number(/Content-Length: (\d+)/.exec(head)?.[1]);
      const end = headerEnd + 4 + length + 2;
      if (this.buffer.length < end) return;
      assert.equal(this.buffer.subarray(end - 2, end).toString('latin1'), '\r\n');
      this.parts.push(Buffer.from(this.buffer.subarray(headerEnd + 4, headerEnd + 4 + length)));
      this.buffer = this.buffer.subarray(end);
      for (const w of this.waiters.splice(0)) w();
    }
  }
  async waitFor(count: number, timeoutMs = 2000): Promise<void> {
    const deadline = Date.now() + timeoutMs;
    while (this.parts.length < count) {
      if (Date.now() > deadline) throw new Error(`timed out waiting for ${count} parts (got ${this.parts.length})`);
      await new Promise<void>((resolve) => {
        this.waiters.push(resolve);
        setTimeout(resolve, 50);
      });
    }
  }
}

function get(port: number, path: string, host = `127.0.0.1:${port}`, method = 'GET'): Promise<IncomingMessage> {
  return new Promise((resolve, reject) => {
    const req = request({ host: '127.0.0.1', port, path, method, headers: { Host: host }, agent: false }, resolve);
    req.on('error', reject);
    req.end();
  });
}

async function body(res: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of res) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks).toString('utf8');
}

async function until(check: () => boolean, timeoutMs = 2000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (!check()) {
    if (Date.now() > deadline) throw new Error('condition not met in time');
    await new Promise((r) => setTimeout(r, 10));
  }
}

const boundaryOf = (res: IncomingMessage): string => {
  const type = String(res.headers['content-type']);
  assert.match(type, /^multipart\/x-mixed-replace; boundary=/);
  return type.split('boundary=')[1]!;
};

describe('webcam MJPEG stream (loopback)', () => {
  let camera: CameraService;
  let server: WebcamHttpServer;
  let t: number;
  let timers: ReturnType<typeof manualTimers>;
  const open: IncomingMessage[] = [];
  const sockets: Socket[] = [];

  beforeEach(async () => {
    t = 10_000;
    timers = manualTimers();
    camera = createCameraService(idleRelay(), () => t);
    server = await startWebcamHttpServer({ feed: camera, placeholderJpeg: PLACEHOLDER, logger: silent, port: 0, now: () => t, timers });
  });

  afterEach(async () => {
    for (const res of open.splice(0)) res.destroy();
    for (const s of sockets.splice(0)) s.destroy();
    await server.close();
    camera.close();
  });

  const stream = async (): Promise<{ res: IncomingMessage; reader: PartReader }> => {
    const res = await get(server.port, '/webcam.mjpg');
    open.push(res);
    assert.equal(res.statusCode, 200);
    return { res, reader: new PartReader(res, boundaryOf(res)) };
  };

  it('binds 127.0.0.1 on the given (ephemeral) port and reports the page URL', () => {
    assert.notEqual(server.port, 7720);
    assert.equal(server.pageUrl, `http://127.0.0.1:${server.port}/webcam`);
    assert.equal(server.streamUrl, `http://127.0.0.1:${server.port}/webcam.mjpg`);
  });

  it('streams multipart JPEG parts: the placeholder first, then each phone frame byte-for-byte', async () => {
    const { res, reader } = await stream();
    assert.equal(res.headers['cache-control'], 'no-store, no-cache, must-revalidate');
    await reader.waitFor(1);
    assert.deepEqual(reader.parts[0], PLACEHOLDER, 'no phone yet: the placeholder');
    camera.streamStarted({ deviceName: 'Pixel 9', facing: 'back' });
    const a = jpeg(5000, 2);
    const b = jpeg(70_000, 3);
    camera.frame(a);
    camera.frame(b);
    await reader.waitFor(3);
    assert.deepEqual(reader.parts[1], a);
    assert.deepEqual(reader.parts[2], b);
  });

  it('a viewer joining mid-stream gets the latest frame right away', async () => {
    camera.streamStarted({ deviceName: 'Pixel 9', facing: 'back' });
    const a = jpeg(3000, 4);
    camera.frame(a);
    const { reader } = await stream();
    await reader.waitFor(1);
    assert.deepEqual(reader.parts[0], a);
  });

  it('sends the placeholder when no frame arrived for over 1.5 s, and when the phone stops', async () => {
    camera.streamStarted({ deviceName: 'Pixel 9', facing: 'back' });
    const { reader } = await stream();
    await reader.waitFor(1); // placeholder (no frame yet)
    const a = jpeg(2000, 5);
    camera.frame(a);
    await reader.waitFor(2);
    t += 1000;
    timers.tick(); // 1 s old: still fresh, nothing new
    t += 400;
    timers.tick(); // 1.4 s
    await new Promise((r) => setTimeout(r, 50));
    assert.equal(reader.parts.length, 2);
    t += 200; // 1.6 s without a frame
    timers.tick();
    await reader.waitFor(3);
    assert.deepEqual(reader.parts[2], PLACEHOLDER);
    t += 300;
    timers.tick(); // the placeholder repeats about once a second, not every tick
    await new Promise((r) => setTimeout(r, 50));
    assert.equal(reader.parts.length, 3);
    t += 1000;
    timers.tick();
    await reader.waitFor(4);
    camera.frame(a); // video is back
    await reader.waitFor(5);
    assert.deepEqual(reader.parts[4], a);
    camera.streamStopped();
    t += 1000;
    timers.tick();
    await reader.waitFor(6);
    assert.deepEqual(reader.parts[5], PLACEHOLDER, 'no phone: the placeholder');
  });

  it('a viewer is camera demand: true on connect, false after it disconnects', async () => {
    assert.equal(camera.demand().want, false);
    const { res, reader } = await stream();
    await reader.waitFor(1);
    assert.equal(camera.demand().want, true);
    assert.deepEqual(camera.demand(), { want: true, width: 1280, height: 720, fps: 30 });
    assert.equal(camera.status().streamViewers, 1);
    res.destroy();
    await until(() => !camera.demand().want);
    assert.equal(camera.status().streamViewers, 0);
    assert.equal(server.viewers(), 0);
  });

  it('serves at most 4 viewers and answers 503 beyond that', async () => {
    for (let i = 0; i < 4; i++) await stream();
    const fifth = await get(server.port, '/webcam.mjpg');
    assert.equal(fifth.statusCode, 503);
    await body(fifth);
    assert.equal(server.viewers(), 4);
    assert.equal(camera.status().streamViewers, 4);
    open.pop()!.destroy(); // one leaves: there is room again
    await until(() => server.viewers() === 3);
    await stream();
    assert.equal(server.viewers(), 4);
  });

  it('rejects non-loopback Host headers with 403 (DNS rebinding)', async () => {
    for (const host of ['evil.example', `evil.example:${server.port}`, `127.0.0.1.evil.example:${server.port}`, `192.168.1.5:${server.port}`, `127.0.0.1:${server.port + 1}`]) {
      const res = await get(server.port, '/webcam.mjpg', host);
      assert.equal(res.statusCode, 403, host);
      await body(res);
    }
    assert.equal(camera.demand().want, false, 'a refused request is not demand');
    for (const host of [`127.0.0.1:${server.port}`, `localhost:${server.port}`, 'localhost']) {
      const res = await get(server.port, '/webcam', host);
      assert.equal(res.statusCode, 200, host);
      await body(res);
    }
    assert.equal(isLoopbackHost(undefined, 7720), false);
    assert.equal(isLoopbackHost('LOCALHOST:7720', 7720), true);
  });

  it('serves the /webcam page for OBS: black, the stream letterboxed, a strict CSP', async () => {
    const res = await get(server.port, '/webcam');
    assert.equal(res.statusCode, 200);
    assert.match(String(res.headers['content-type']), /^text\/html/);
    const csp = String(res.headers['content-security-policy']);
    assert.match(csp, /default-src 'none'/);
    assert.match(csp, new RegExp(`img-src http://127\\.0\\.0\\.1:${server.port}(;|$)`));
    const html = await body(res);
    assert.match(html, /<title>MobiDeck Webcam<\/title>/);
    assert.match(html, /background:#000/);
    assert.match(html, /object-fit:contain/);
    assert.match(html, /width:100vw;height:100vh/);
    assert.ok(html.includes(`<img src="http://127.0.0.1:${server.port}/webcam.mjpg"`));
    assert.doesNotMatch(html, /<script/);
    assert.equal(camera.demand().want, false, 'the page itself is not demand (its <img> is)');
  });

  it('404 for other paths, 405 for other methods; HEAD on the stream adds no viewer', async () => {
    const missing = await get(server.port, '/');
    assert.equal(missing.statusCode, 404);
    await body(missing);
    const post = await get(server.port, '/webcam.mjpg', undefined, 'POST');
    assert.equal(post.statusCode, 405);
    await body(post);
    const head = await get(server.port, '/webcam.mjpg', undefined, 'HEAD');
    assert.equal(head.statusCode, 200);
    await body(head);
    assert.equal(server.viewers(), 0);
    assert.equal(camera.demand().want, false);
  });

  it('drops frames for a viewer that does not read, instead of buffering them', async () => {
    const socket = connect({ host: '127.0.0.1', port: server.port });
    sockets.push(socket);
    await new Promise<void>((resolve) => socket.once('connect', () => resolve()));
    socket.write(`GET /webcam.mjpg HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\n\r\n`);
    await until(() => server.viewers() === 1);
    socket.pause(); // never reads: the kernel buffers fill, then the server's queue would grow
    camera.streamStarted({ deviceName: 'Pixel 9', facing: 'back' });
    const frame = jpeg(512 * 1024, 9);
    const sent = 200; // 100 MiB offered in total
    for (let i = 0; i < sent; i++) {
      camera.frame(frame);
      if (i % 10 === 0) await new Promise((r) => setImmediate(r));
    }
    const dropped = server.droppedFrames();
    assert.ok(dropped > sent / 2, `most frames dropped for the stalled viewer (${dropped}/${sent})`);
    // What was not dropped is bounded: about the 1 MiB queue limit plus one frame, plus kernel buffers.
    assert.ok((sent - dropped) * frame.length < 40 * 1024 * 1024, `bounded (${sent - dropped} frames written)`);
  });
});
