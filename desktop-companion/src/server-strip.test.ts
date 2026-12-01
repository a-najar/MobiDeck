// End-to-end v1.2 Touch strip over a real WebSocket: fake frontmost source, fake volume/brightness
// backends, fake executor and fake icon loader. Nothing here touches the OS.

import { describe, it, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { startServer } from './server.ts';
import type { CompanionServer } from './server.ts';
import { PairingService } from './pairing.ts';
import { createFileDeviceStore } from './device-store.ts';
import { validateProfileConfig } from './config.ts';
import type { ProfileConfig } from './config.ts';
import type { Command } from './actions/types.ts';
import { createStripService } from './strip/service.ts';
import type { StripService } from './strip/service.ts';
import { encodeRgbaPng, sha256Hex } from './images/png.ts';
import { TestClient } from './testing/ws-client.ts';
import type { Msg } from './testing/ws-client.ts';
import { FakeFrontmost, FakeLevels, FakeSlider } from './testing/strip-fakes.ts';
import { NO_IMAGES } from './images/resolver.ts';

const DEVICE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const silent = { info() {}, warn() {}, error() {} };
const SAFARI = { name: 'Safari', bundleId: 'com.apple.Safari', path: '/Applications/Safari.app', pid: 501 };
const icon = encodeRgbaPng(4, 4, new Uint8Array(64).fill(200));

function profile(touchStrip?: unknown): ProfileConfig {
  const r = validateProfileConfig({
    name: 'Test',
    columns: 2,
    rows: 1,
    pages: [{ id: 'main', name: 'Main', keys: [{ id: 'say-hi', slot: 0, label: 'Hi', action: { type: 'text', text: 'hi' } }] }],
    ...(touchStrip === undefined ? {} : { touchStrip }),
  });
  assert.ok(r.ok, JSON.stringify(!r.ok && r.errors));
  return r.config;
}

const tick = (ms = 10): Promise<void> => new Promise((r) => setTimeout(r, ms));

describe('companion server — Touch strip (v1.2)', () => {
  let dir: string;
  let server: CompanionServer;
  let pairing: PairingService;
  let strip: StripService;
  let frontmost: FakeFrontmost;
  let levels: FakeLevels;
  let volume: FakeSlider;
  let brightness: FakeSlider;
  let executed: Command[][];
  const clients: TestClient[] = [];

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-strip-'));
    pairing = new PairingService({ store: createFileDeviceStore(dir) });
    frontmost = new FakeFrontmost();
    levels = new FakeLevels();
    volume = new FakeSlider('volume');
    brightness = new FakeSlider('brightness', { step: 1 / 16, relative: true });
    executed = [];
    strip = createStripService({
      platform: 'mac',
      logger: silent,
      deps: { frontmost, levels, sliders: [brightness, volume], loadAppIcon: async (path) => (path === SAFARI.path ? { hash: sha256Hex(icon), bytes: icon } : undefined) },
    });
    server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000001', serverName: 'Test Mac' },
      pairing,
      config: profile(),
      platform: 'mac',
      executor: {
        async run(commands) {
          executed.push(commands);
          return { ok: true };
        },
      },
      logger: silent,
      strip,
    });
  });

  afterEach(async () => {
    for (const c of clients.splice(0)) c.ws.terminate();
    await server.close();
    strip.close();
    rmSync(dir, { recursive: true, force: true });
  });

  const connect = async (): Promise<TestClient> => {
    const c = new TestClient(server.port);
    clients.push(c);
    await c.opened;
    return c;
  };

  /** Pairs and returns the client plus the first strip (sent right after the layout). */
  const pair = async (): Promise<{ client: TestClient; strip: Msg }> => {
    const client = await connect();
    client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: pairing.code });
    assert.equal((await client.next())['type'], 'welcome');
    assert.equal((await client.next())['type'], 'layout');
    const first = await client.next();
    assert.equal(first['type'], 'strip');
    return { client, strip: first };
  };

  const press = async (client: TestClient, keyId: string): Promise<Msg[]> => {
    client.send({ type: 'press', keyId, requestId: `r-${keyId}` });
    const out: Msg[] = [];
    for (;;) {
      const msg = await client.next();
      out.push(msg);
      if (msg['type'] === 'pressResult') return out;
    }
  };

  it('sends the strip after the layout; watchers run only while a phone is connected', async () => {
    assert.equal(frontmost.active, false);
    assert.equal(levels.active, false);
    const { client, strip: first } = await pair();
    assert.equal(first['app'], null);
    assert.deepEqual(first['escape'], { kind: 'button', id: 'strip:esc', label: 'esc', icon: 'escape' });
    assert.equal(first['functionKeys'], true);
    assert.deepEqual((first['controls'] as Msg[]).map((c) => c['id']), ['strip:brightness', 'strip:volume', 'strip:mute', 'strip:playPause']);
    assert.ok(!JSON.stringify(first).includes('action'));
    assert.equal(frontmost.active, true);
    assert.equal(levels.active, true);
    client.close();
    await client.closed;
    await tick();
    assert.equal(frontmost.active, false);
    assert.equal(levels.active, false);
  });

  it('follows the frontmost app: new strip with the app name, then again with its icon (served by getImage)', async () => {
    const { client } = await pair();
    frontmost.emit(SAFARI);
    const withoutIcon = await client.next();
    assert.equal(withoutIcon['type'], 'strip');
    assert.deepEqual(withoutIcon['app'], { name: 'Safari' });
    assert.equal((withoutIcon['items'] as Msg[])[0]?.['id'], 'strip:back');
    const withIcon = await client.next();
    assert.deepEqual(withIcon['app'], { name: 'Safari', image: sha256Hex(icon) });
    client.send({ type: 'getImage', hash: sha256Hex(icon) });
    const image = await client.next();
    assert.equal(image['type'], 'image');
    assert.equal(sha256Hex(Buffer.from(image['data'], 'base64')), sha256Hex(icon));
    // The same app again is not a change.
    frontmost.emit({ ...SAFARI });
    client.send({ type: 'getImage', hash: 'f'.repeat(64) });
    assert.equal((await client.next())['code'], 'UNKNOWN_IMAGE');
  });

  it('press resolves strip:* and fn:* against the current strip, UNKNOWN_KEY otherwise', async () => {
    const { client } = await pair();
    frontmost.emit({ name: 'Firefox' });
    assert.equal((await client.next())['type'], 'strip');

    let replies = await press(client, 'strip:back');
    assert.deepEqual(replies.at(-1), { type: 'pressResult', requestId: 'r-strip:back', keyId: 'strip:back', ok: true });
    assert.ok(executed.at(-1)?.[0]?.args.join(' ').includes('keystroke "[" using {command down}'));

    await press(client, 'strip:esc');
    assert.ok(executed.at(-1)?.[0]?.args.join(' ').includes('key code 53'));
    await press(client, 'fn:f5');
    assert.ok(executed.at(-1)?.[0]?.args.join(' ').includes('key code 96'));
    await press(client, 'strip:mute');
    assert.ok(executed.at(-1)?.[0]?.args.join(' ').includes('output muted'));

    // Finder's "Quick Look" is not in Firefox's strip; fn:f13 is never a function key here.
    for (const id of ['strip:quick-look', 'fn:f13', 'strip:volume', 'strip:']) {
      replies = await press(client, id);
      assert.equal(replies[0]?.['code'], 'UNKNOWN_KEY', id);
      assert.equal(replies.at(-1)?.['ok'], false, id);
    }
    // Profile keys still work and never resolve against the strip.
    replies = await press(client, 'say-hi');
    assert.equal(replies.at(-1)?.['ok'], true);
  });

  it('emoji scrubber entries type their emoji', async () => {
    const { client } = await pair();
    frontmost.emit({ name: 'Messages', bundleId: 'com.apple.MobileSMS' });
    const next = await client.next();
    const scrubber = (next['items'] as Msg[])[0]!;
    assert.equal(scrubber['kind'], 'scrubber');
    const entry = (scrubber['items'] as Msg[])[2]!;
    await press(client, entry['id'] as string);
    const cmd = executed.at(-1)?.[0];
    assert.equal(cmd?.env['MD_TEXT'], entry['glyph']);
  });

  it('slide: clamps, applies via the backend, echoes sliderValue; external changes are pushed', async () => {
    const { client } = await pair();
    client.send({ type: 'slide', id: 'strip:volume', value: 1.4 });
    const echo = await client.next();
    assert.deepEqual(echo, { type: 'sliderValue', id: 'strip:volume', value: 1 });
    assert.deepEqual(volume.applied.map((a) => a.target), [1]);

    // Relative brightness: the backend gets the change since the current estimate.
    client.send({ type: 'slide', id: 'strip:brightness', value: 0.75 });
    assert.deepEqual(await client.next(), { type: 'sliderValue', id: 'strip:brightness', value: 0.75 });
    assert.deepEqual(brightness.applied, [{ target: 0.75, current: 0.5 }]);

    await new Promise((r) => setTimeout(r, 1600)); // past the post-apply grace period
    levels.emit({ volume: 0.25 }); // volume keys pressed on the computer
    assert.deepEqual(await client.next(), { type: 'sliderValue', id: 'strip:volume', value: 0.25 });
  });

  it('slide errors: unknown slider → UNKNOWN_KEY (open), malformed → BAD_MESSAGE, > 30/s → RATE_LIMITED', async () => {
    const { client } = await pair();
    client.send({ type: 'slide', id: 'strip:mute', value: 0.5 });
    assert.equal((await client.next())['code'], 'UNKNOWN_KEY');
    client.send({ type: 'slide', id: 'strip:nope', value: 0.5 });
    assert.equal((await client.next())['code'], 'UNKNOWN_KEY');
    client.send({ type: 'slide', id: 'strip:volume', value: 'loud' });
    assert.equal((await client.next())['code'], 'BAD_MESSAGE');

    await new Promise((r) => setTimeout(r, 1050)); // the slides above count toward the 1 s window
    let release!: () => void;
    volume.gate = new Promise((r) => (release = r));
    for (let i = 0; i < 31; i++) client.send({ type: 'slide', id: 'strip:volume', value: i / 100 });
    const limited = await client.next();
    assert.equal(limited['code'], 'RATE_LIMITED');
    volume.gate = undefined;
    release();
    // Coalesced: the first slide, then only the latest of the accepted ones.
    assert.deepEqual(await client.next(), { type: 'sliderValue', id: 'strip:volume', value: 0.29 });
    assert.deepEqual(volume.applied.map((a) => a.target), [0, 0.29]);
    assert.equal(client.ws.readyState, client.ws.OPEN);
  });

  it('slide before authentication closes with NOT_AUTHENTICATED (4001)', async () => {
    const client = await connect();
    client.send({ type: 'slide', id: 'strip:volume', value: 0.5 });
    assert.equal((await client.next())['code'], 'NOT_AUTHENTICATED');
    assert.equal((await client.closed).code, 4001);
  });

  it('a profile reload re-sends the strip only when it changed; disabling sends an empty strip', async () => {
    const { client } = await pair();
    server.updateConfig(profile(), NO_IMAGES); // same strip: nothing
    server.updateConfig(profile({ escape: false, controls: ['volume'] }), NO_IMAGES);
    const changed = await client.next();
    assert.equal(changed['type'], 'strip');
    assert.equal(changed['escape'], null);
    assert.deepEqual((changed['controls'] as Msg[]).map((c) => c['id']), ['strip:volume']);
    assert.equal((await press(client, 'strip:esc'))[0]?.['code'], 'UNKNOWN_KEY');

    server.updateConfig(profile({ enabled: false }), NO_IMAGES);
    const empty = await client.next();
    assert.deepEqual(empty, { type: 'strip', app: null, escape: null, items: [], controls: [], functionKeys: false });
    assert.equal(frontmost.active, false, 'no watchers while the strip is off');
    assert.equal((await press(client, 'fn:f1'))[0]?.['code'], 'UNKNOWN_KEY');
  });

  it('per-app items from the profile override the built-in defaults', async () => {
    const { client } = await pair();
    server.updateConfig(profile({ apps: { Safari: [{ id: 'reader', label: 'Reader', icon: 'file', action: { type: 'hotkey', keys: ['cmd', 'shift', 'r'] } }] } }), NO_IMAGES);
    frontmost.emit(SAFARI);
    let msg = await client.next();
    while ((msg['app'] as Msg | null)?.['image'] === undefined) msg = await client.next();
    assert.deepEqual((msg['items'] as Msg[]).map((i) => i['id']), ['strip:reader']);
    await press(client, 'strip:reader');
    assert.ok(executed.at(-1)?.[0]?.args.join(' ').includes('keystroke "r" using {command down, shift down}'));
  });

  it('a server without a strip service never sends strip', async () => {
    const plain = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000002', serverName: 'Plain' },
      pairing,
      config: profile(),
      platform: 'mac',
      executor: { run: async () => ({ ok: true }) },
      logger: silent,
    });
    try {
      const client = new TestClient(plain.port);
      clients.push(client);
      await client.opened;
      client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: pairing.code });
      assert.equal((await client.next())['type'], 'welcome');
      assert.equal((await client.next())['type'], 'layout');
      // Messages arrive in order: if a strip had been sent, it would come before this error.
      client.send({ type: 'slide', id: 'strip:volume', value: 0.5 });
      assert.equal((await client.next())['code'], 'UNKNOWN_KEY');
    } finally {
      await plain.close();
    }
  });
});
